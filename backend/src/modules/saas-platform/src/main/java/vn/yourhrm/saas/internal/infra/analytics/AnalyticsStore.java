package vn.yourhrm.saas.internal.infra.analytics;

import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.instant;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.strings;
import static vn.yourhrm.saas.internal.infra.integration.ApiClientStore.textArray;

import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.Instant;
import java.util.List;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Repository;
import vn.yourhrm.saas.internal.infra.SaasDb;

/** Report designs and dashboards ({@code saas.report_design}, {@code saas.dashboard}; BR-SAAS-049/050). */
@Repository
public class AnalyticsStore {

    public record Design(UUID id, String name, String description, String datasetCode, String parametersJson,
            String visualization, String specJson, String visibility, UUID ownerUserId, Instant createdAt,
            Instant updatedAt, int version) {
    }

    public record Dashboard(UUID id, String name, List<String> audiencePermissions, String widgetsJson,
            UUID ownerUserId, Instant createdAt, Instant updatedAt, int version, List<String> audienceRoles) {
    }

    private static final String DESIGN = """
            id, name, description, dataset_code, parameters::text, visualization, spec::text, visibility,
            owner_user_id, created_at, updated_at, version""";
    private static final String DASHBOARD = """
            id, name, audience_permissions, widgets::text, owner_user_id, created_at, updated_at, version,
            audience_roles""";

    private final SaasDb saas;

    public AnalyticsStore(SaasDb saas) {
        this.saas = saas;
    }

    public UUID insertDesign(UUID tenantId, String name, String description, String dataset, String params,
            String visualization, String spec, String visibility, UUID owner) {
        return saas.jdbc().sql("""
                        insert into saas.report_design (tenant_id, name, description, dataset_code, parameters,
                               visualization, spec, visibility, owner_user_id)
                        values (:t, :n, :d, :ds, cast(:p as jsonb), :v, cast(:s as jsonb), :vis, :o) returning id""")
                .param("t", tenantId).param("n", name).param("d", description).param("ds", dataset)
                .param("p", params).param("v", visualization).param("s", spec).param("vis", visibility)
                .param("o", owner).query(UUID.class).single();
    }

    public void updateDesign(UUID id, String name, String description, String dataset, String params,
            String visualization, String spec, String visibility) {
        saas.jdbc().sql("""
                        update saas.report_design set name = :n, description = :d, dataset_code = :ds,
                               parameters = cast(:p as jsonb), visualization = :v, spec = cast(:s as jsonb),
                               visibility = :vis, updated_at = now(), version = version + 1
                         where id = :id""")
                .param("n", name).param("d", description).param("ds", dataset).param("p", params)
                .param("v", visualization).param("s", spec).param("vis", visibility).param("id", id).update();
    }

    public void deleteDesign(UUID id) {
        saas.jdbc().sql("delete from saas.report_design where id = :id").param("id", id).update();
    }

    public Optional<Design> design(UUID id) {
        return saas.jdbc().sql("select " + DESIGN + " from saas.report_design where id = :id").param("id", id)
                .query(AnalyticsStore::design).optional();
    }

    /** The user's own designs and those shared with the tenant. */
    public List<Design> designsVisibleTo(UUID userId) {
        return saas.jdbc().sql("select " + DESIGN + " from saas.report_design"
                        + " where owner_user_id = :u or visibility = 'TENANT' order by name, id")
                .param("u", userId).query(AnalyticsStore::design).list();
    }

    public UUID insertDashboard(UUID tenantId, String name, List<String> roles, List<String> audience,
            String widgets, UUID owner) {
        return saas.jdbc().sql("""
                        insert into saas.dashboard (tenant_id, name, audience_roles, audience_permissions, widgets,
                               owner_user_id)
                        values (:t, :n, cast(:r as text[]), cast(:a as text[]), cast(:w as jsonb), :o) returning id""")
                .param("t", tenantId).param("n", name).param("r", textArray(roles)).param("a", textArray(audience))
                .param("w", widgets)
                .param("o", owner).query(UUID.class).single();
    }

    public void updateDashboard(UUID id, String name, List<String> roles, List<String> audience, String widgets) {
        saas.jdbc().sql("""
                        update saas.dashboard set name = :n, audience_roles = cast(:r as text[]),
                               audience_permissions = cast(:a as text[]),
                               widgets = cast(:w as jsonb), updated_at = now(), version = version + 1
                         where id = :id""")
                .param("n", name).param("r", textArray(roles)).param("a", textArray(audience)).param("w", widgets)
                .param("id", id).update();
    }

    public void deleteDashboard(UUID id) {
        saas.jdbc().sql("delete from saas.dashboard where id = :id").param("id", id).update();
    }

    public Optional<Dashboard> dashboard(UUID id) {
        return saas.jdbc().sql("select " + DASHBOARD + " from saas.dashboard where id = :id").param("id", id)
                .query(AnalyticsStore::dashboard).optional();
    }

    public List<Dashboard> dashboards() {
        return saas.jdbc().sql("select " + DASHBOARD + " from saas.dashboard order by name, id")
                .query(AnalyticsStore::dashboard).list();
    }

    static Design design(ResultSet rs, int n) throws SQLException {
        return new Design(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3), rs.getString(4),
                rs.getString(5), rs.getString(6), rs.getString(7), rs.getString(8), rs.getObject(9, UUID.class),
                instant(rs.getTimestamp(10)), instant(rs.getTimestamp(11)), rs.getInt(12));
    }

    static Dashboard dashboard(ResultSet rs, int n) throws SQLException {
        return new Dashboard(rs.getObject(1, UUID.class), rs.getString(2), strings(rs.getArray(3)), rs.getString(4),
                rs.getObject(5, UUID.class), instant(rs.getTimestamp(6)), instant(rs.getTimestamp(7)), rs.getInt(8),
                strings(rs.getArray(9)));
    }
}
