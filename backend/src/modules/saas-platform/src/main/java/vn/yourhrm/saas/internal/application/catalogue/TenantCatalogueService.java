package vn.yourhrm.saas.internal.application.catalogue;

import java.math.BigDecimal;
import java.sql.Array;
import java.sql.SQLException;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The operator console (US-SAAS-013, BR-SAAS-032): the tenant catalogue (state, modules, legal entities, billable
 * count) and the role-based menu of the signed-in operator. Reads SaaS tables only: modules come from the current
 * subscription's plan plus enabled tenant-wide module entitlements; legal entities and the billable count from the
 * latest month-end usage ({@code saas.usage_record} BILLABLE_PERSON, D-10), so a tenant without a month-end snapshot
 * yet shows none. No tenant business data is read (BR-SAAS-033).
 */
@Service
public class TenantCatalogueService {

    /**
     * @param legalEntities   legal entities with billable usage in {@code usageMonth}
     * @param billablePersons sum of BILLABLE_PERSON over legal entities and modules of {@code usageMonth} (null = none)
     */
    public record TenantEntry(UUID id, String slug, String name, String state, String tier, Instant createdAt,
            Instant activatedAt, List<String> modules, String planCode, LocalDate usageMonth, int legalEntities,
            BigDecimal billablePersons, long openSupportGrants) {
    }

    /** One menu section of the console and the platform roles that open it. */
    public record MenuItem(String key, String labelVi, String labelEn, String path, Set<String> roles) {
    }

    public record Console(UUID operatorId, Set<String> roles, List<MenuItem> menu) {
    }

    static final List<MenuItem> MENU = List.of(
            new MenuItem("tenants", "Danh mục tenant", "Tenant catalogue", "/api/v1/platform/console/tenants",
                    Set.of(PlatformOperator.COMMERCIAL_ADMIN, PlatformOperator.SUPPORT_AGENT,
                            PlatformOperator.PLATFORM_OPS, PlatformOperator.SECURITY_OFFICER)),
            new MenuItem("commercial", "Thuê bao & quyền sử dụng", "Subscriptions & entitlements",
                    "/api/v1/platform/commercial", Set.of(PlatformOperator.COMMERCIAL_ADMIN)),
            new MenuItem("support", "Truy cập hỗ trợ", "Support access", "/api/v1/platform/support/grants",
                    Set.of(PlatformOperator.SUPPORT_AGENT)),
            new MenuItem("legal-packs", "Gói tham số pháp lý", "Legal parameter packs",
                    "/api/v1/platform/legal-packs", Set.of(PlatformOperator.LEGAL_AUTHOR,
                            PlatformOperator.LEGAL_APPROVER, PlatformOperator.LEGAL_PUBLISHER)),
            new MenuItem("master-data", "Dữ liệu danh mục toàn cục", "Global master data",
                    "/api/v1/platform/master-data/releases", Set.of(PlatformOperator.MASTER_DATA_AUTHOR,
                            PlatformOperator.MASTER_DATA_APPROVER)),
            new MenuItem("ops", "Vận hành nền tảng", "Platform operations", "/api/v1/platform/ops",
                    Set.of(PlatformOperator.PLATFORM_OPS)),
            new MenuItem("audit", "Nhật ký nền tảng & truy cập", "Platform audit & operator access",
                    "/api/v1/platform/audit/events", Set.of(PlatformOperator.SECURITY_OFFICER)));

    private final PlatformDb db;
    private final BusinessClock clock;

    public TenantCatalogueService(PlatformDb db, BusinessClock clock) {
        this.db = db;
        this.clock = clock;
    }

    /** The menu sections the operator's roles open (the back-office shows only those). */
    public Console console(PlatformOperator operator) {
        List<MenuItem> menu = MENU.stream().filter(m -> m.roles().stream().anyMatch(operator.roles()::contains))
                .toList();
        return new Console(operator.operatorId(), operator.roles(), menu);
    }

    @PlatformTransactional(readOnly = true)
    public List<TenantEntry> tenants(String state, String query) {
        LocalDate today = clock.today();
        String q = query == null || query.isBlank() ? null : "%" + query.strip().toLowerCase() + "%";
        return db.jdbc().sql("""
                        select t.id, t.slug, t.name, t.state, t.tier, t.created_at, t.activated_at,
                               array(select m from (
                                       select jsonb_array_elements_text(pv.modules) as m
                                         from saas.subscription s join saas.plan_version pv on pv.id = s.plan_version_id
                                        where s.tenant_id = t.id and s.status in ('TRIAL', 'ACTIVE')
                                          and s.start_date <= :d and (s.end_date is null or s.end_date > :d)
                                       union
                                       select substr(e.feature_key, 8) from saas.entitlement e
                                        where e.tenant_id = t.id and e.feature_key like 'module.%' and e.is_enabled
                                          and e.legal_entity_id is null and e.valid_from <= :d
                                          and (e.valid_to is null or e.valid_to > :d)) mods order by m) as modules,
                               (select p.code from saas.subscription s join saas.plan_version pv on pv.id = s.plan_version_id
                                  join saas.plan p on p.id = pv.plan_id
                                 where s.tenant_id = t.id and s.status in ('TRIAL', 'ACTIVE') and s.start_date <= :d
                                   and (s.end_date is null or s.end_date > :d)
                                 order by s.start_date desc limit 1) as plan_code,
                               u.usage_month, coalesce(u.les, 0), u.billable,
                               (select count(*) from saas.support_grant g
                                 where g.tenant_id = t.id and g.status in ('REQUESTED', 'APPROVED', 'ACTIVE')) as grants
                          from saas.tenant t
                          left join lateral (
                                select r.usage_month, count(distinct r.legal_entity_id) as les, sum(r.quantity) as billable
                                  from saas.usage_record r
                                 where r.tenant_id = t.id and r.metric_code = 'BILLABLE_PERSON'
                                   and r.usage_month = (select max(x.usage_month) from saas.usage_record x
                                                         where x.tenant_id = t.id and x.metric_code = 'BILLABLE_PERSON')
                                 group by r.usage_month) u on true
                         where t.id <> sys.global_tenant_id()
                           and (cast(:s as text) is null or t.state = :s)
                           and (cast(:q as text) is null or lower(t.name) like :q or t.slug like :q)
                         order by t.name""")
                .param("d", today).param("s", state).param("q", q)
                .query((rs, n) -> new TenantEntry(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getTimestamp(6).toInstant(),
                        rs.getTimestamp(7) == null ? null : rs.getTimestamp(7).toInstant(), strings(rs.getArray(8)),
                        rs.getString(9), rs.getObject(10, LocalDate.class), rs.getInt(11), rs.getBigDecimal(12),
                        rs.getLong(13)))
                .list();
    }

    private static List<String> strings(Array a) throws SQLException {
        return a == null ? List.of() : new ArrayList<>(Arrays.stream((Object[]) a.getArray()).map(String::valueOf)
                .toList());
    }

}
