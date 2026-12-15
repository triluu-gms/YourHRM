package vn.yourhrm.saas.internal.infra.integration;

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

/** Connections and runs of the integration hub ({@code saas.integration_connection}, {@code integration_run}). */
@Repository
public class IntegrationStore {

    public record Connection(UUID tenantId, UUID id, String connectorCode, String name, UUID legalEntityId,
            String configJson, List<String> credentialFields, Instant credentialsSetAt, String status,
            boolean alertOnFailure, Instant lastRunAt, String lastRunStatus, Instant createdAt, Instant updatedAt) {
    }

    public record Run(UUID id, UUID connectionId, String operation, String status, int attempt, UUID retryOf,
            String trigger, String requestSummary, String responseSummary, String externalRef, String error,
            Instant startedAt, Instant finishedAt, UUID startedBy) {
    }

    private static final String CONN = """
            tenant_id, id, connector_code, name, legal_entity_id, config::text, credential_fields, credentials_set_at,
            status, alert_on_failure, last_run_at, last_run_status, created_at, updated_at""";
    private static final String RUN = """
            id, connection_id, operation, status, attempt, retry_of, trigger, request_summary::text,
            response_summary::text, external_ref, error, started_at, finished_at, started_by""";

    private final SaasDb saas;

    public IntegrationStore(SaasDb saas) {
        this.saas = saas;
    }

    public void insert(UUID tenantId, UUID id, String code, String name, UUID le, String configJson, UUID userId) {
        saas.jdbc().sql("""
                        insert into saas.integration_connection (tenant_id, id, connector_code, name, legal_entity_id,
                               config, created_by, updated_by)
                        values (:t, :id, :c, :n, :le, cast(:cfg as jsonb), :u, :u)""")
                .param("t", tenantId).param("id", id).param("c", code).param("n", name).param("le", le)
                .param("cfg", configJson).param("u", userId).update();
    }

    public List<Connection> list() {
        return saas.jdbc().sql("select " + CONN + " from saas.integration_connection where status <> 'DELETED'"
                + " order by connector_code, created_at").query(IntegrationStore::connection).list();
    }

    public Optional<Connection> find(UUID id) {
        return saas.jdbc().sql("select " + CONN + " from saas.integration_connection where id = :id"
                + " and status <> 'DELETED'").param("id", id).query(IntegrationStore::connection).optional();
    }

    public void update(UUID id, String name, UUID le, String configJson, String status, boolean alert, UUID userId) {
        saas.jdbc().sql("""
                        update saas.integration_connection set name = :n, legal_entity_id = :le,
                               config = cast(:cfg as jsonb), status = :s, alert_on_failure = :a, updated_at = now(),
                               updated_by = :u, version = version + 1
                         where id = :id and status <> 'DELETED'""")
                .param("n", name).param("le", le).param("cfg", configJson).param("s", status).param("a", alert)
                .param("u", userId).param("id", id).update();
    }

    public void setCredentials(UUID id, byte[] sealed, List<String> fields, UUID userId) {
        saas.jdbc().sql("""
                        update saas.integration_connection set credentials_enc = :c,
                               credential_fields = cast(:f as text[]), credentials_set_at = now(), updated_at = now(),
                               updated_by = :u, version = version + 1
                         where id = :id and status <> 'DELETED'""")
                .param("c", sealed).param("f", textArray(fields)).param("u", userId).param("id", id).update();
    }

    public Optional<byte[]> credentials(UUID id) {
        return saas.jdbc().sql("select credentials_enc from saas.integration_connection where id = :id")
                .param("id", id).query((rs, n) -> rs.getBytes(1)).optional();
    }

    public void delete(UUID id, UUID userId) {
        saas.jdbc().sql("""
                        update saas.integration_connection set status = 'DELETED', credentials_enc = null,
                               credential_fields = '{}', updated_at = now(), updated_by = :u, version = version + 1
                         where id = :id and status <> 'DELETED'""")
                .param("u", userId).param("id", id).update();
    }

    public UUID startRun(UUID tenantId, UUID connectionId, String operation, int attempt, UUID retryOf,
            String trigger, String requestJson, UUID userId) {
        return saas.jdbc().sql("""
                        insert into saas.integration_run (tenant_id, connection_id, operation, attempt, retry_of,
                               trigger, request_summary, started_by)
                        values (:t, :c, :op, :a, :r, :tr, cast(:req as jsonb), :u) returning id""")
                .param("t", tenantId).param("c", connectionId).param("op", operation).param("a", attempt)
                .param("r", retryOf).param("tr", trigger).param("req", requestJson).param("u", userId)
                .query(UUID.class).single();
    }

    public void finishRun(UUID runId, UUID connectionId, String status, String externalRef, String responseJson,
            String error) {
        saas.jdbc().sql("""
                        update saas.integration_run set status = :s, external_ref = :ref,
                               response_summary = cast(:resp as jsonb), error = :e, finished_at = now()
                         where id = :id""")
                .param("s", status).param("ref", externalRef).param("resp", responseJson).param("e", error)
                .param("id", runId).update();
        saas.jdbc().sql("""
                        update saas.integration_connection set last_run_at = now(), last_run_status = :s
                         where id = :c""")
                .param("s", status).param("c", connectionId).update();
    }

    public Optional<Run> run(UUID id) {
        return saas.jdbc().sql("select " + RUN + " from saas.integration_run where id = :id").param("id", id)
                .query(IntegrationStore::run).optional();
    }

    public boolean retried(UUID runId) {
        return saas.jdbc().sql("select exists (select 1 from saas.integration_run where retry_of = :r)")
                .param("r", runId).query(Boolean.class).single();
    }

    public List<Run> runs(UUID connectionId, String status, int limit) {
        return saas.jdbc().sql("select " + RUN + " from saas.integration_run"
                        + " where (cast(:c as uuid) is null or connection_id = :c)"
                        + " and (cast(:s as text) is null or status = :s) order by started_at desc, id desc limit :n")
                .param("c", connectionId).param("s", status).param("n", limit).query(IntegrationStore::run).list();
    }

    static Connection connection(ResultSet rs, int n) throws SQLException {
        return new Connection(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                rs.getString(4), rs.getObject(5, UUID.class), rs.getString(6), strings(rs.getArray(7)),
                instant(rs.getTimestamp(8)), rs.getString(9), rs.getBoolean(10), instant(rs.getTimestamp(11)),
                rs.getString(12), instant(rs.getTimestamp(13)), instant(rs.getTimestamp(14)));
    }

    static Run run(ResultSet rs, int n) throws SQLException {
        return new Run(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3), rs.getString(4),
                rs.getInt(5), rs.getObject(6, UUID.class), rs.getString(7), rs.getString(8), rs.getString(9),
                rs.getString(10), rs.getString(11), instant(rs.getTimestamp(12)), instant(rs.getTimestamp(13)),
                rs.getObject(14, UUID.class));
    }
}
