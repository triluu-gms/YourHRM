package vn.yourhrm.people.internal.application.timeline;

import java.time.Instant;
import java.time.LocalDate;
import java.time.OffsetDateTime;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.people.internal.application.EmployeeAccess;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrJson;
import vn.yourhrm.people.internal.infra.HrTransactional;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Dev1 ppl-p2, BR-PPL-006: the employee timeline. A read model ({@code hr.timeline_entry}) fed by a trigger on
 * {@code hr.outbox_event}, so every People change that publishes an event appears with its effective date, entry date,
 * actor and source document, and the entries are append-only (a correction is a new entry). Salary entries are listed
 * only to users with {@code hr.compensation.view} on the employment (they never carry amounts: the trigger drops them).
 */
@Service
public class TimelineService {

    public static final Set<String> CATEGORIES = Set.of("HIRE", "ASSIGNMENT", "SALARY", "CONTRACT", "SUSPENSION",
            "DISCIPLINE", "REWARD", "APPRAISAL", "TRAINING", "SEPARATION", "PERSONAL");
    static final int LIMIT = 1000;

    public record Entry(UUID id, String category, String eventType, LocalDate effectiveDate, Instant recordedAt,
            UUID actorUserId, UUID employmentId, UUID legalEntityId, String sourceDocumentKind,
            UUID sourceDocumentId, boolean retro, Map<String, Object> summary) {
    }

    private final HrDb db;
    private final HrJson json;
    private final EmployeeAccess access;
    private final BusinessClock clock;

    public TimelineService(HrDb db, HrJson json, EmployeeAccess access, BusinessClock clock) {
        this.db = db;
        this.json = json;
        this.access = access;
        this.clock = clock;
    }

    /** The employment's entries plus the person-level ones (personal data) of its person. */
    @HrTransactional(readOnly = true)
    public List<Entry> ofEmployment(UUID employmentId, Set<String> categories, LocalDate from, LocalDate to) {
        LocalDate today = clock.today();
        access.require(PeoplePermissions.TIMELINE_VIEW, employmentId, today);
        UUID person = db.jdbc().sql("select person_id from hr.employment where tenant_id = :t and id = :id")
                .param("t", tenant()).param("id", employmentId).query(UUID.class).single();
        Map<UUID, Boolean> salaryAllowed = new HashMap<>();
        salaryAllowed.put(employmentId, access.can(PeoplePermissions.COMPENSATION_VIEW, employmentId, today));
        return query("(te.employment_id = :e or (te.employment_id is null and te.person_id = :p))",
                Map.of("e", employmentId, "p", person), categories, from, to, salaryAllowed);
    }

    /** Every employment of the person the caller may see, plus the person-level entries. */
    @HrTransactional(readOnly = true)
    public List<Entry> ofPerson(UUID personId, Set<String> categories, LocalDate from, LocalDate to) {
        LocalDate today = clock.today();
        access.requirePerson(PeoplePermissions.TIMELINE_VIEW, personId, today);
        List<UUID> visible = db.jdbc().sql("select id from hr.employment where tenant_id = :t and person_id = :p")
                .param("t", tenant()).param("p", personId).query(UUID.class).list().stream()
                .filter(e -> access.can(PeoplePermissions.TIMELINE_VIEW, e, today)).toList();
        Map<UUID, Boolean> salaryAllowed = new HashMap<>();
        visible.forEach(e -> salaryAllowed.put(e, access.can(PeoplePermissions.COMPENSATION_VIEW, e, today)));
        String where = visible.isEmpty() ? "(te.person_id = :p and te.employment_id is null)"
                : "((te.employment_id is null and te.person_id = :p) or te.employment_id in (:es))";
        Map<String, Object> params = visible.isEmpty() ? Map.of("p", personId)
                : Map.of("p", personId, "es", visible);
        return query(where, params, categories, from, to, salaryAllowed);
    }

    private List<Entry> query(String where, Map<String, Object> params, Set<String> categories, LocalDate from,
            LocalDate to, Map<UUID, Boolean> salaryAllowed) {
        if (categories != null && !CATEGORIES.containsAll(categories)) {
            throw ApiException.unprocessable("invalid-category", "Categories: " + CATEGORIES);
        }
        var spec = db.jdbc().sql("""
                        select te.* from hr.timeline_entry te
                         where te.tenant_id = :t and %s
                           and (cast(:cats as text) is null or te.category = any(string_to_array(:cats, ',')))
                           and (cast(:from as date) is null or te.effective_date >= :from)
                           and (cast(:to as date) is null or te.effective_date <= :to)
                         order by te.effective_date desc nulls last, te.recorded_at desc, te.id desc
                         limit :lim""".formatted(where))
                .param("t", tenant())
                .param("cats", categories == null || categories.isEmpty() ? null : String.join(",", categories))
                .param("from", from).param("to", to).param("lim", LIMIT);
        for (var p : params.entrySet()) {
            spec = spec.param(p.getKey(), p.getValue());
        }
        return spec.query((rs, n) -> {
            OffsetDateTime rec = rs.getObject("recorded_at", OffsetDateTime.class);
            return new Entry(rs.getObject("id", UUID.class), rs.getString("category"), rs.getString("event_type"),
                    rs.getObject("effective_date", LocalDate.class), rec == null ? null : rec.toInstant(),
                    rs.getObject("actor_user_id", UUID.class), rs.getObject("employment_id", UUID.class),
                    rs.getObject("legal_entity_id", UUID.class), rs.getString("source_document_kind"),
                    rs.getObject("source_document_id", UUID.class), rs.getBoolean("is_retro"),
                    json.map(rs.getString("summary")));
        }).list().stream()
                .filter(e -> !"SALARY".equals(e.category())
                        || Boolean.TRUE.equals(salaryAllowed.get(e.employmentId())))
                .toList();
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }
}
