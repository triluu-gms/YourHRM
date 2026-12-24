package vn.yourhrm.payroll.internal.infra.runscope;

import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.run.PopulationFilter;
import vn.yourhrm.payroll.internal.domain.runscope.RunScopes.Scope;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/** SQL of {@code pay.run_scope} (BR-PAY-073). */
@Component
public class RunScopeStore {

    /** A stored scope. */
    public record Row(UUID id, UUID runId, Scope scope, String note, int version) {
    }

    private final PayDb db;
    private final JsonMapper json;

    public RunScopeStore(PayDb db, JsonMapper json) {
        this.db = db;
        this.json = json;
    }

    private static UUID tenant() {
        return TenantContext.current().tenantId();
    }

    private static UUID user() {
        return TenantContext.current().userAccountId();
    }

    public UUID insert(UUID runId, Scope scope, PopulationFilter stored, String note) {
        UUID id = Ids.newId();
        Map<String, Object> f = stored == null ? null : stored.toMap();
        db.jdbc().sql("""
                        insert into pay.run_scope (tenant_id, id, run_id, scope_kind, run_mode, population_filter, note,
                               created_by, updated_by)
                        values (:t, :id, :r, :k, :m, cast(:f as jsonb), :n, :u, :u)""")
                .param("t", tenant()).param("id", id).param("r", runId).param("k", scope.kind())
                .param("m", scope.mode()).param("f", f == null ? null : json.writeValueAsString(f))
                .param("n", note).param("u", user()).update();
        return id;
    }

    public void update(UUID runId, String kind, PopulationFilter stored) {
        Map<String, Object> f = stored == null ? null : stored.toMap();
        db.jdbc().sql("""
                        update pay.run_scope set scope_kind = :k, population_filter = cast(:f as jsonb),
                               updated_by = :u, version = version + 1
                         where tenant_id = :t and run_id = :r""")
                .param("k", kind).param("f", f == null ? null : json.writeValueAsString(f)).param("u", user())
                .param("t", tenant()).param("r", runId).update();
    }

    public Optional<Row> of(UUID runId) {
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and run_id = :r")
                .param("t", tenant()).param("r", runId).query(this::row).optional();
    }

    public List<Row> of(Collection<UUID> runIds) {
        if (runIds.isEmpty()) {
            return List.of();
        }
        return db.jdbc().sql(COLUMNS + " where tenant_id = :t and run_id in (:r)")
                .param("t", tenant()).param("r", runIds).query(this::row).list();
    }

    public boolean simulation(UUID runId) {
        return db.jdbc().sql("""
                        select count(*) from pay.run_scope
                         where tenant_id = :t and run_id = :r and run_mode = 'SIMULATION'""")
                .param("t", tenant()).param("r", runId).query(Integer.class).single() > 0;
    }

    /** The simulations among the runs. */
    public Set<UUID> simulations(Collection<UUID> runIds) {
        if (runIds.isEmpty()) {
            return Set.of();
        }
        return db.jdbc().sql("""
                        select run_id from pay.run_scope
                         where tenant_id = :t and run_id in (:r) and run_mode = 'SIMULATION'""")
                .param("t", tenant()).param("r", runIds).query(UUID.class).list().stream()
                .collect(Collectors.toSet());
    }

    private static final String COLUMNS = """
            select id, run_id, scope_kind, run_mode, population_filter::text as pf, note, version
              from pay.run_scope""";

    @SuppressWarnings("unchecked")
    private Row row(java.sql.ResultSet rs, int n) throws java.sql.SQLException {
        String pf = rs.getString("pf");
        PopulationFilter f = pf == null ? PopulationFilter.NONE : PopulationFilter.fromMap(json.readValue(pf, Map.class));
        return new Row(rs.getObject("id", UUID.class), rs.getObject("run_id", UUID.class),
                new Scope(rs.getString("scope_kind"), rs.getString("run_mode"), f), rs.getString("note"),
                rs.getInt("version"));
    }
}
