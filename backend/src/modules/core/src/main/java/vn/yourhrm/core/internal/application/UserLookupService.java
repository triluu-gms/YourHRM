package vn.yourhrm.core.internal.application;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;
import vn.yourhrm.core.api.EmploymentPlacements;
import vn.yourhrm.core.api.EmploymentPlacements.Placement;
import vn.yourhrm.core.api.UserDirectory;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * {@link UserDirectory} (CORE-P2-41): {@code core.user_account} by accent-insensitive display name
 * ({@code sys.search_key}; per tenant, no extra index: user tables are small), plus the job title and org unit
 * of the user's employment today from People's {@link EmploymentPlacements} (names resolved in Core). A failing or
 * missing People side only drops those two labels.
 */
@Service
class UserLookupService implements UserDirectory {

    private static final Logger log = LoggerFactory.getLogger(UserLookupService.class);

    private record Row(UUID userId, String displayName, UUID employmentId, boolean active) {
    }

    private final JdbcClient jdbc;
    private final ObjectProvider<EmploymentPlacements> placements;
    private final BusinessClock clock;

    UserLookupService(JdbcClient jdbc, ObjectProvider<EmploymentPlacements> placements, BusinessClock clock) {
        this.jdbc = jdbc;
        this.placements = placements;
        this.clock = clock;
    }

    @Override
    @Transactional(readOnly = true)
    public List<UserSummary> search(String query, int limit) {
        String q = query == null ? "" : query.strip();
        if (q.codePointCount(0, q.length()) < MIN_QUERY_LENGTH) {
            return List.of();
        }
        int n = limit <= 0 ? DEFAULT_LIMIT : Math.min(limit, MAX_LIMIT);
        List<Row> rows = jdbc.sql("""
                        select u.id, u.display_name, u.employment_id, true as active
                          from core.user_account u
                         where u.tenant_id = :t and u.status = 'ACTIVE' and u.display_name is not null
                           and (u.expires_at is null or u.expires_at > now())
                           and sys.search_key(u.display_name) like '%' || sys.search_key(:q) || '%'
                         order by (sys.search_key(u.display_name) like sys.search_key(:q) || '%') desc,
                                  u.display_name, u.id
                         limit :n""")
                .param("t", tenant()).param("q", escapeLike(q)).param("n", n)
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getBoolean(4)))
                .list();
        return new ArrayList<>(label(rows).values());
    }

    @Override
    @Transactional(readOnly = true)
    public Map<UUID, UserSummary> find(Collection<UUID> userIds) {
        Set<UUID> ids = new LinkedHashSet<>();
        if (userIds != null) {
            userIds.stream().filter(Objects::nonNull).forEach(ids::add);
        }
        if (ids.isEmpty()) {
            return Map.of();
        }
        List<Row> rows = jdbc.sql("""
                        select u.id, u.display_name, u.employment_id, u.status = 'ACTIVE' as active
                          from core.user_account u
                         where u.tenant_id = :t and u.id in (:ids) and u.display_name is not null
                         order by u.display_name, u.id""")
                .param("t", tenant()).param("ids", ids)
                .query((rs, i) -> new Row(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getBoolean(4)))
                .list();
        return label(rows);
    }

    /** Adds job title and org unit names (in force today) to the rows, keeping their order. */
    private Map<UUID, UserSummary> label(List<Row> rows) {
        LocalDate today = clock.today();
        Set<UUID> employments = new HashSet<>();
        rows.stream().map(Row::employmentId).filter(Objects::nonNull).forEach(employments::add);
        Map<UUID, Placement> placed = employments.isEmpty() ? Map.of() : placementsOf(employments, today);
        Set<UUID> jobs = new HashSet<>();
        Set<UUID> units = new HashSet<>();
        placed.values().forEach(p -> {
            if (p.jobTitleId() != null) {
                jobs.add(p.jobTitleId());
            }
            if (p.orgUnitId() != null) {
                units.add(p.orgUnitId());
            }
        });
        Map<UUID, String> jobNames = new HashMap<>();
        if (!jobs.isEmpty()) {
            jdbc.sql("select id, name_vi from core.job_title where tenant_id = :t and id in (:ids)")
                    .param("t", tenant()).param("ids", jobs)
                    .query((rs, i) -> jobNames.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        }
        Map<UUID, String> unitNames = new HashMap<>();
        if (!units.isEmpty()) {
            jdbc.sql("""
                            select org_unit_id, name_vi from core.org_unit_version
                             where tenant_id = :t and org_unit_id in (:ids) and valid_during @> cast(:d as date)""")
                    .param("t", tenant()).param("ids", units).param("d", today)
                    .query((rs, i) -> unitNames.put(rs.getObject(1, UUID.class), rs.getString(2))).list();
        }
        Map<UUID, UserSummary> out = new LinkedHashMap<>();
        for (Row r : rows) {
            Placement p = r.employmentId() == null ? null : placed.get(r.employmentId());
            out.put(r.userId(), new UserSummary(r.userId(), r.displayName(),
                    p == null ? null : jobNames.get(p.jobTitleId()), p == null ? null : unitNames.get(p.orgUnitId()),
                    r.active()));
        }
        return out;
    }

    private Map<UUID, Placement> placementsOf(Set<UUID> employments, LocalDate today) {
        try {
            Map<UUID, Placement> m = placements.getIfAvailable(() -> EmploymentPlacements.NONE)
                    .placements(employments, today);
            return m == null ? Map.of() : m;
        } catch (RuntimeException e) {
            log.warn("Employment placements unavailable; user lookup shows names only", e);
            return Map.of(); // labels are a convenience: the picker still works on names
        }
    }

    /** Escapes the LIKE wildcards of user input (default escape character backslash). */
    static String escapeLike(String s) {
        return s.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_");
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
