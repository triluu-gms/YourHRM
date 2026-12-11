package vn.yourhrm.saas.internal.infra.entitlement;

import java.math.BigDecimal;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.internal.domain.entitlement.EntitlementRow;
import vn.yourhrm.saas.internal.domain.entitlement.PlanTerms;
import vn.yourhrm.saas.internal.infra.SaasDb;

/**
 * Reads entitlements ({@code saas.entitlement}, tenant rows under RLS), the tenant's current plan
 * ({@code saas.subscription} → {@code saas.plan_version} → {@code saas.plan}) and the baseline list
 * ({@code saas.baseline_capability}). Read-only: the SaaS runtime role may write entitlements, but provisioning and
 * plan changes (operator back-office) are what write them.
 */
@Repository
public class EntitlementStore {

    private final SaasDb db;
    private final JsonMapper json;

    public EntitlementStore(SaasDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    /** Rows of the bound tenant valid on {@code asOf}. */
    public List<EntitlementRow> rowsOn(LocalDate asOf) {
        return db.jdbc().sql("""
                        select feature_key, legal_entity_id, is_enabled, limit_value, source, valid_from, valid_to
                          from saas.entitlement
                         where valid_during @> cast(:d as date)
                         order by feature_key, legal_entity_id nulls first""")
                .param("d", asOf)
                .query((rs, n) -> new EntitlementRow(rs.getString(1), rs.getObject(2, UUID.class), rs.getBoolean(3),
                        rs.getBigDecimal(4), rs.getString(5), rs.getObject(6, LocalDate.class),
                        rs.getObject(7, LocalDate.class)))
                .list();
    }

    /**
     * Every feature key the bound tenant was entitled to on some day up to {@code asOf}: the modules of every
     * subscription started by then (its module items, else its plan's modules), its plan's features that were on, and
     * the enabled entitlement rows, tenant-wide plus those of {@code legalEntityId} (null = of every legal entity).
     * What is in here but off today has ended: read-only (US-SAAS-007). A legal entity a tenant-wide module was
     * switched off for also counts as having had it (its rows can be read, which is harmless: there are none).
     */
    public List<String> everOnUntil(LocalDate asOf, UUID legalEntityId) {
        return db.jdbc().sql("""
                        select 'module.' || i.item_code
                          from saas.subscription_item i
                         where i.start_date <= :d
                        union
                        select 'module.' || m.code
                          from saas.subscription s
                          join saas.plan_version pv on pv.id = s.plan_version_id
                          cross join lateral jsonb_array_elements_text(pv.modules) as m(code)
                         where s.start_date <= :d
                           and not exists (select 1 from saas.subscription_item i
                                            where i.tenant_id = s.tenant_id and i.subscription_id = s.id)
                        union
                        select f.key
                          from saas.subscription s
                          join saas.plan_version pv on pv.id = s.plan_version_id
                          cross join lateral jsonb_each_text(pv.features) as f(key, value)
                         where s.start_date <= :d and f.value = 'true'
                        union
                        select feature_key
                          from saas.entitlement
                         where is_enabled and lower(valid_during) <= cast(:d as date)
                           and (legal_entity_id is null or cast(:le as uuid) is null or legal_entity_id = :le)""")
                .param("d", asOf).param("le", legalEntityId).query(String.class).list();
    }

    public List<String> baselineOn(LocalDate asOf) {
        return db.jdbc().sql("""
                        select feature_key from saas.baseline_capability
                         where valid_from <= :d and (valid_to is null or valid_to > :d)
                         order by feature_key""")
                .param("d", asOf).query(String.class).list();
    }

    /**
     * The subscription that runs on {@code asOf} (TRIAL, ACTIVE or PAST_DUE; {@code end_date} is the last day
     * included), the latest started first.
     */
    public Optional<PlanTerms> planOn(LocalDate asOf) {
        return db.jdbc().sql("""
                        select s.id, s.status, p.code, pv.plan_version,
                               -- US-SAAS-007: module items, when the subscription has any, replace the plan's list
                               case when exists (select 1 from saas.subscription_item i
                                                  where i.tenant_id = s.tenant_id and i.subscription_id = s.id)
                                    then coalesce((select jsonb_agg(i.item_code order by i.item_code)
                                                     from saas.subscription_item i
                                                    where i.tenant_id = s.tenant_id and i.subscription_id = s.id
                                                      and i.start_date <= :d
                                                      and (i.end_date is null or i.end_date >= :d)), '[]'::jsonb)
                                    else pv.modules end::text,
                               pv.features::text, pv.limits::text
                          from saas.subscription s
                          join saas.plan_version pv on pv.id = s.plan_version_id
                          join saas.plan p on p.id = pv.plan_id
                         where s.status in ('TRIAL', 'ACTIVE', 'PAST_DUE')
                           and s.start_date <= :d and (s.end_date is null or s.end_date >= :d)
                         order by s.start_date desc, s.id desc
                         limit 1""")
                .param("d", asOf)
                .query(this::plan).optional();
    }

    private PlanTerms plan(ResultSet rs, int n) throws SQLException {
        List<String> modules = new ArrayList<>();
        json.readTree(rs.getString(5)).forEach(m -> modules.add(m.asString()));
        Map<String, Boolean> features = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : json.readTree(rs.getString(6)).properties()) {
            features.put(e.getKey(), e.getValue().asBoolean());
        }
        Map<String, BigDecimal> limits = new LinkedHashMap<>();
        for (Map.Entry<String, JsonNode> e : json.readTree(rs.getString(7)).properties()) {
            if (e.getValue().isNumber()) {
                limits.put(e.getKey(), e.getValue().decimalValue());
            }
        }
        return new PlanTerms(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getInt(4), modules,
                features, limits);
    }
}
