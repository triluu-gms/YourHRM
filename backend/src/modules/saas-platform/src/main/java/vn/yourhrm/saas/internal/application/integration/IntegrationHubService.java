package vn.yourhrm.saas.internal.application.integration;

import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Context;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Descriptor;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Field;
import vn.yourhrm.saas.internal.application.integration.IntegrationConnector.Result;
import vn.yourhrm.saas.internal.domain.integration.PayloadMasker;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.integration.IntegrationStore;
import vn.yourhrm.saas.internal.infra.integration.IntegrationStore.Connection;
import vn.yourhrm.saas.internal.infra.integration.IntegrationStore.Run;
import vn.yourhrm.saas.internal.infra.integration.SecretEnvelope;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The integration hub (BR-SAAS-068): the catalogue of connectors, the tenant's connections (non-secret settings,
 * credentials envelope-encrypted under the tenant's keyring and never returned, only the names of the fields set),
 * test / run / retry with an execution log whose summaries are masked ({@link PayloadMasker}), and an in-app + e-mail
 * alert to the users holding {@code saas.integration.update} when a run fails (once per connection and day).
 * <p>
 * D-dev4-15: test / run / retry only queue the run (RUNNING, the caller's input envelope-encrypted on the run, a job of
 * queue {@code integration}); {@link IntegrationWorker} executes it ({@link #prepare} → connector → {@link #complete})
 * and the input is erased when the run finishes. A connector whose descriptor sends data outside Vietnam
 * ({@code dataResidency = OUTSIDE_VN}) is created DISABLED and neither activated nor run until the Tenant Admin
 * records the cross-border transfer assessment ({@link #assessTransfer}). Every outbound call of a connector passes
 * its egress allow-list and the SSRF checks ({@link ConnectorEgress}).
 */
@Service
public class IntegrationHubService {

    public record ConnectorView(Descriptor descriptor) {
    }

    /** A connection as the Tenant Admin sees it: never a credential value. */
    public record ConnectionView(UUID id, String connectorCode, String connectorName, boolean stub, String name,
            UUID legalEntityId, Map<String, Object> config, List<String> credentialFields, Instant credentialsSetAt,
            boolean credentialsComplete, String status, boolean alertOnFailure, Instant lastRunAt,
            String lastRunStatus, Instant createdAt, String dataResidency, boolean transferAssessmentRequired,
            Instant transferAssessedAt, String transferAssessmentRef) {
    }

    /** What the worker needs to call the connector outside any transaction. */
    public record Prepared(UUID runId, UUID jobId, Connection connection, IntegrationConnector connector,
            String operation, String trigger, Context context, Map<String, Object> input) {
    }

    public record NewConnection(String connectorCode, String name, UUID legalEntityId, Map<String, Object> config,
            Boolean alertOnFailure) {
    }

    public record Change(String name, UUID legalEntityId, Map<String, Object> config, String status,
            Boolean alertOnFailure) {
    }

    public record RunView(UUID id, UUID connectionId, String operation, String status, int attempt, UUID retryOf,
            String trigger, Map<String, Object> request, Map<String, Object> response, String externalRef,
            String error, Instant startedAt, Instant finishedAt, boolean retried) {
    }

    private static final TypeReference<Map<String, Object>> MAP = new TypeReference<>() {
    };
    private static final TypeReference<Map<String, String>> STRINGS = new TypeReference<>() {
    };
    public static final String RUN_FAILED_NOTICE = TenantNotices.INTEGRATION_RUN_FAILED;

    private final IntegrationStore store;
    private final List<IntegrationConnector> connectors;
    private final SecretEnvelope envelope;
    private final ObjectProvider<TenantNotices> notices;
    private final JsonMapper json;
    private final OutboundUrlPolicy urls;

    public IntegrationHubService(IntegrationStore store, ObjectProvider<IntegrationConnector> connectors,
            SecretEnvelope envelope, ObjectProvider<TenantNotices> notices, JsonMapper json, OutboundUrlPolicy urls) {
        this.store = store;
        // none at all when the stubs are switched off and no live connector exists (production, SAAS-P2C-09)
        this.connectors = connectors.orderedStream().toList();
        this.envelope = envelope;
        this.notices = notices;
        this.json = json;
        this.urls = urls;
    }

    public List<Descriptor> catalogue() {
        return connectors.stream().map(IntegrationConnector::descriptor)
                .sorted(java.util.Comparator.comparing(Descriptor::category).thenComparing(Descriptor::code)).toList();
    }

    @SaasTransactional(readOnly = true)
    public List<ConnectionView> list() {
        return store.list().stream().map(this::view).toList();
    }

    @SaasTransactional(readOnly = true)
    public ConnectionView get(UUID id) {
        return view(connection(id));
    }

    @SaasTransactional
    public ConnectionView create(NewConnection n) {
        if (n == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        IntegrationConnector c = connector(n.connectorCode());
        TenantContext ctx = TenantContext.current();
        UUID id = Ids.newId();
        // a connector sending data abroad starts DISABLED: it waits for the transfer assessment (D-dev4-15)
        store.insert(ctx.tenantId(), id, c.descriptor().code(), name(n.name()), n.legalEntityId(),
                configJson(c.descriptor(), n.config()), outsideVn(c.descriptor()) ? "DISABLED" : "ACTIVE",
                !Boolean.FALSE.equals(n.alertOnFailure()), ctx.userAccountId());
        return get(id);
    }

    @SaasTransactional
    public ConnectionView update(UUID id, Change ch) {
        Connection conn = connection(id);
        if (ch == null) {
            throw ApiException.unprocessable("invalid-request", "A body is required");
        }
        String status = ch.status() == null ? conn.status() : ch.status();
        if (!Set.of("ACTIVE", "DISABLED").contains(status)) {
            throw ApiException.unprocessable("invalid-status", "status is ACTIVE or DISABLED");
        }
        Descriptor d = connector(conn.connectorCode()).descriptor();
        if ("ACTIVE".equals(status) && !"ACTIVE".equals(conn.status())) {
            requireTransferAssessed(d, conn);
        }
        store.update(id, ch.name() == null ? conn.name() : name(ch.name()),
                ch.legalEntityId() == null ? conn.legalEntityId() : ch.legalEntityId(),
                ch.config() == null ? conn.configJson() : configJson(d, ch.config()), status,
                ch.alertOnFailure() == null ? conn.alertOnFailure() : ch.alertOnFailure(),
                TenantContext.current().userAccountId());
        return get(id);
    }

    /**
     * Replaces the stored credentials by {@code values} merged over the current ones (a blank value removes the
     * field). Only the connector's credential fields are accepted; the values are never returned.
     */
    @SaasTransactional
    public ConnectionView setCredentials(UUID id, Map<String, String> values) {
        Connection conn = connection(id);
        Descriptor d = connector(conn.connectorCode()).descriptor();
        Set<String> allowed = d.credentialFields().stream().map(Field::name).collect(Collectors.toSet());
        if (values == null || values.isEmpty()) {
            throw ApiException.unprocessable("credentials-required", "At least one credential field is required");
        }
        for (String k : values.keySet()) {
            if (!allowed.contains(k)) {
                throw ApiException.unprocessable("unknown-credential-field", "Unknown credential field " + k,
                        Map.of("field", k));
            }
        }
        Map<String, String> merged = new LinkedHashMap<>(credentialsOf(conn));
        values.forEach((k, v) -> {
            if (v == null || v.isBlank()) {
                merged.remove(k);
            } else {
                merged.put(k, v.strip());
            }
        });
        UUID tenant = TenantContext.current().tenantId();
        store.setCredentials(id, merged.isEmpty() ? null : envelope.seal(tenant, context(id),
                json.writeValueAsString(merged)), List.copyOf(merged.keySet()), TenantContext.current()
                        .userAccountId());
        return get(id);
    }

    /**
     * Records that the cross-border transfer of the connection's data was assessed (PDPL 2025 / Decree 13 transfer
     * impact assessment; D-dev4-15): {@code reference} names the assessment document. It does not activate the
     * connection.
     */
    @SaasTransactional
    public ConnectionView assessTransfer(UUID id, String reference) {
        Connection conn = connection(id);
        if (!outsideVn(connector(conn.connectorCode()).descriptor())) {
            throw ApiException.unprocessable("transfer-assessment-not-applicable",
                    "The connector keeps the data in Vietnam");
        }
        if (reference == null || reference.isBlank() || reference.strip().length() > 200) {
            throw ApiException.unprocessable("reference-required",
                    "The reference of the assessment (at most 200 characters) is required");
        }
        store.assessTransfer(id, reference.strip(), TenantContext.current().userAccountId());
        return get(id);
    }

    @SaasTransactional
    public void delete(UUID id) {
        connection(id);
        store.delete(id, TenantContext.current().userAccountId());
    }

    /** Queues a check of the connection (trigger TEST). */
    @SaasTransactional
    public RunView test(UUID id) {
        Connection conn = connection(id);
        requireTransferAssessed(connector(conn.connectorCode()).descriptor(), conn);
        return queue(conn, "connection_test", Map.of(), 1, null, "TEST");
    }

    /** Queues {@code operation} (trigger MANUAL). */
    @SaasTransactional
    public RunView run(UUID id, String operation, Map<String, Object> input) {
        Connection conn = connection(id);
        if (!"ACTIVE".equals(conn.status())) {
            throw ApiException.conflict("connection-disabled", "The connection is disabled");
        }
        Descriptor d = connector(conn.connectorCode()).descriptor();
        if (operation == null || !d.operations().contains(operation)) {
            throw ApiException.unprocessable("unknown-operation", "The connector has no operation " + operation,
                    Map.of("operations", d.operations()));
        }
        return queue(conn, operation, input == null ? Map.of() : input, 1, null, "MANUAL");
    }

    /** Runs a FAILED run again with its original input (attempt + 1); a run is retried once. */
    @SaasTransactional
    public RunView retry(UUID runId, Map<String, Object> input) {
        Run r = store.run(runId).orElseThrow(() -> ApiException.notFound("integration run", runId));
        if (!"FAILED".equals(r.status()) || store.retried(runId)) {
            throw ApiException.conflict("run-not-retryable", "Only a failed run that was not retried yet is retried");
        }
        Connection conn = connection(r.connectionId());
        if (!"ACTIVE".equals(conn.status())) {
            throw ApiException.conflict("connection-disabled", "The connection is disabled");
        }
        // the log keeps a masked summary only: the caller (module or admin) supplies the input again
        return queue(conn, r.operation(), input == null ? Map.of() : input, r.attempt() + 1, r.id(), "RETRY");
    }

    @SaasTransactional(readOnly = true)
    public RunView run(UUID runId) {
        return view(store.run(runId).orElseThrow(() -> ApiException.notFound("integration run", runId)));
    }

    @SaasTransactional(readOnly = true)
    public List<RunView> runs(UUID connectionId, String status, int limit) {
        if (connectionId != null) {
            connection(connectionId);
        }
        return store.runs(connectionId, status, Math.max(1, Math.min(limit, 500))).stream().map(this::view).toList();
    }

    // ---------------------------------------------------------------- execution

    private RunView queue(Connection conn, String operation, Map<String, Object> input, int attempt, UUID retryOf,
            String trigger) {
        TenantContext ctx = TenantContext.current();
        UUID runId = store.startRun(ctx.tenantId(), conn.id(), operation, attempt, retryOf, trigger,
                json.writeValueAsString(PayloadMasker.mask(input)), ctx.userAccountId());
        store.queueRun(ctx.tenantId(), runId, envelope.seal(ctx.tenantId(), inputContext(runId),
                json.writeValueAsString(input)));
        return view(store.run(runId).orElseThrow());
    }

    /**
     * The worker's first step (tenant context of the job): the RUNNING run with its decrypted input, connection
     * settings and credentials; empty when the run is finished already or does not belong to the job (the job then
     * just finishes). A connection disabled (or not assessed for a transfer abroad) since queueing fails the run.
     */
    @SaasTransactional
    public java.util.Optional<Prepared> prepare(UUID runId, UUID jobId) {
        UUID tenant = TenantContext.current().tenantId();
        Run r = store.run(runId).orElse(null);
        if (r == null || !"RUNNING".equals(r.status())) {
            store.finishJob(tenant, jobId, "SUCCEEDED", null);
            return java.util.Optional.empty();
        }
        Connection conn = store.find(r.connectionId()).orElse(null);
        IntegrationConnector connector = conn == null ? null : connectors.stream()
                .filter(c -> c.descriptor().code().equals(conn.connectorCode())).findFirst().orElse(null);
        String refused = conn == null ? "The connection was deleted"
                : connector == null ? "Unknown connector " + conn.connectorCode()
                : !"ACTIVE".equals(conn.status()) && !"TEST".equals(r.trigger()) ? "The connection is disabled"
                : outsideVn(connector.descriptor()) && conn.transferAssessedAt() == null
                        ? "The cross-border transfer assessment is not recorded" : null;
        if (refused != null) {
            store.finishRun(runId, r.connectionId(), "FAILED", null, "{}", refused);
            store.finishJob(tenant, jobId, "SUCCEEDED", null);
            return java.util.Optional.empty();
        }
        byte[] sealed = store.runInput(runId).orElse(null);
        Map<String, Object> input = sealed == null ? Map.of()
                : json.readValue(envelope.open(tenant, inputContext(runId), sealed), MAP);
        Context context = new Context(tenant, conn.id(), conn.legalEntityId(), parse(conn.configJson()),
                credentialsOf(conn), new ConnectorEgress(connector.descriptor().egressHosts(), urls));
        return java.util.Optional.of(new Prepared(runId, jobId, conn, connector, r.operation(), r.trigger(), context,
                input));
    }

    /** Calls the connector of a prepared run (no transaction held: a live connector waits on the network). */
    public static Result call(Prepared p) {
        try {
            Result result = "connection_test".equals(p.operation()) ? p.connector().test(p.context())
                    : p.connector().run(p.context(), p.operation(), p.input());
            return result == null ? Result.failed("The connector answered nothing") : result;
        } catch (RuntimeException e) {
            return Result.failed(e.getClass().getSimpleName() + (e.getMessage() == null ? "" : ": "
                    + e.getMessage()));
        }
    }

    /** The worker's last step: the run's outcome (masked), its input erased, its job finished, the alert. */
    @SaasTransactional
    public RunView complete(Prepared p, Result result) {
        String error = result.ok() ? null : truncate(result.error());
        store.finishRun(p.runId(), p.connection().id(), result.ok() ? "SUCCEEDED" : "FAILED", result.externalRef(),
                json.writeValueAsString(PayloadMasker.mask(result.response() == null ? Map.of() : result.response())),
                error);
        store.finishJob(TenantContext.current().tenantId(), p.jobId(), "SUCCEEDED", null);
        if (!result.ok() && p.connection().alertOnFailure() && !"TEST".equals(p.trigger())) {
            alert(p.connection(), p.operation(), p.runId());
        }
        return view(store.run(p.runId()).orElseThrow());
    }

    private void alert(Connection conn, String operation, UUID runId) {
        TenantNotices n = notices.getIfAvailable();
        if (n == null) {
            return;
        }
        n.notify(new TenantNotices.Notice(RUN_FAILED_NOTICE, SaasPermissions.INTEGRATION_UPDATE,
                Map.of("connection", conn.name(), "connector", conn.connectorCode(), "operation", operation),
                "integration_run", runId, "/saas/integrations?connection=" + conn.id(),
                "integration-failed:" + conn.id() + ":" + java.time.LocalDate.now()));
    }

    // ---------------------------------------------------------------- helpers

    private static boolean outsideVn(Descriptor d) {
        return IntegrationConnector.RESIDENCY_OUTSIDE_VN.equals(d.dataResidency());
    }

    private static void requireTransferAssessed(Descriptor d, Connection conn) {
        if (outsideVn(d) && conn.transferAssessedAt() == null) {
            throw ApiException.conflict("transfer-assessment-required", "The connector sends data outside Vietnam:"
                    + " record the cross-border transfer assessment first");
        }
    }

    private Connection connection(UUID id) {
        return store.find(id).orElseThrow(() -> ApiException.notFound("integration connection", id));
    }

    private IntegrationConnector connector(String code) {
        return connectors.stream().filter(c -> c.descriptor().code().equals(code)).findFirst()
                .orElseThrow(() -> ApiException.unprocessable("unknown-connector", "Unknown connector " + code));
    }

    private Map<String, String> credentialsOf(Connection conn) {
        byte[] sealed = store.credentials(conn.id()).orElse(null);
        if (sealed == null) {
            return Map.of();
        }
        return json.readValue(envelope.open(TenantContext.current().tenantId(), context(conn.id()), sealed), STRINGS);
    }

    private String configJson(Descriptor d, Map<String, Object> config) {
        Map<String, Object> c = config == null ? Map.of() : config;
        Set<String> allowed = d.configFields().stream().map(Field::name).collect(Collectors.toSet());
        for (String k : c.keySet()) {
            if (!allowed.contains(k)) {
                throw ApiException.unprocessable("unknown-config-field", "Unknown setting " + k + " (credentials "
                        + "go to the credential store)", Map.of("field", k));
            }
        }
        return json.writeValueAsString(c);
    }

    private Map<String, Object> parse(String text) {
        return text == null || text.isBlank() ? Map.of() : json.readValue(text, MAP);
    }

    private ConnectionView view(Connection c) {
        Descriptor d = connectors.stream().map(IntegrationConnector::descriptor)
                .filter(x -> x.code().equals(c.connectorCode())).findFirst().orElse(null);
        boolean complete = d != null && d.credentialFields().stream().filter(Field::required)
                .allMatch(f -> c.credentialFields().contains(f.name()));
        return new ConnectionView(c.id(), c.connectorCode(), d == null ? c.connectorCode() : d.nameEn(),
                d != null && d.stub(), c.name(), c.legalEntityId(), parse(c.configJson()), c.credentialFields(),
                c.credentialsSetAt(), complete, c.status(), c.alertOnFailure(), c.lastRunAt(), c.lastRunStatus(),
                c.createdAt(), d == null ? null : d.dataResidency(), d != null && outsideVn(d)
                        && c.transferAssessedAt() == null, c.transferAssessedAt(), c.transferAssessmentRef());
    }

    private RunView view(Run r) {
        return new RunView(r.id(), r.connectionId(), r.operation(), r.status(), r.attempt(), r.retryOf(), r.trigger(),
                parse(r.requestSummary()), parse(r.responseSummary()), r.externalRef(), r.error(), r.startedAt(),
                r.finishedAt(), "FAILED".equals(r.status()) && store.retried(r.id()));
    }

    private static String inputContext(UUID runId) {
        return "saas.integration_run|" + runId + "|input";
    }

    private static String context(UUID id) {
        return "saas.integration_connection|" + id + "|credentials";
    }

    private static String name(String name) {
        if (name == null || name.isBlank() || name.strip().length() > 120) {
            throw ApiException.unprocessable("name-required", "A name of at most 120 characters is required");
        }
        return name.strip();
    }

    private static String truncate(String s) {
        return s == null ? "failed" : s.length() > 500 ? s.substring(0, 500) : s;
    }
}
