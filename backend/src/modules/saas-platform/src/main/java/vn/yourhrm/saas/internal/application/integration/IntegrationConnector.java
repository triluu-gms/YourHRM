package vn.yourhrm.saas.internal.application.integration;

import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * A connector of the integration hub (BR-SAAS-068, ADR-0016): a Spring bean the hub finds by its code. The hub owns
 * the connection, its encrypted credentials, the masked execution log, retries and failure alerts; the connector only
 * talks to the remote system. A connector never logs credentials and returns summaries without personal data (the hub
 * masks them again).
 */
public interface IntegrationConnector {

    Descriptor descriptor();

    /** Checks the configuration and credentials (no business effect). */
    Result test(Context context);

    /** Runs one of {@link Descriptor#operations()} with {@code input}. */
    Result run(Context context, String operation, Map<String, Object> input);

    /** A configuration or credential field. */
    record Field(String name, String labelVi, String labelEn, boolean required) {
    }

    /** Where a connector sends data (D-dev4-15). */
    String RESIDENCY_VN = "VN";
    String RESIDENCY_OUTSIDE_VN = "OUTSIDE_VN";

    /**
     * @param category      ACCOUNTING, BANK, SOCIAL_INSURANCE, E_SIGNATURE, ...
     * @param stub          a certified-connector stub: it never calls the vendor (Phase 2 ships stubs only)
     * @param dataResidency {@link #RESIDENCY_VN} or {@link #RESIDENCY_OUTSIDE_VN}: a connection of the latter is
     *                      activated only after the cross-border transfer assessment is recorded (D-dev4-15)
     * @param egressHosts   the only hosts the connector may call ({@code host} or {@code *.domain}); every call also
     *                      passes the SSRF checks of D-dev4-08 ({@link Context#egress})
     */
    record Descriptor(String code, String category, String nameVi, String nameEn, String vendor, boolean stub,
            List<Field> configFields, List<Field> credentialFields, List<String> operations, String dataResidency,
            List<String> egressHosts) {
    }

    /**
     * What a call sees: the connection's settings, its decrypted credentials (in memory only) and the egress check
     * every outbound URL must pass (allow-list of the descriptor + {@code OutboundUrlPolicy}; connect to the checked
     * addresses only, as {@code HttpWebhookTransport} does).
     */
    record Context(UUID tenantId, UUID connectionId, UUID legalEntityId, Map<String, Object> config,
            Map<String, String> credentials, ConnectorEgress egress) {

        @Override
        public String toString() {
            return "Context[tenant=" + tenantId + ", connection=" + connectionId + "]";   // never the credentials
        }
    }

    /** The outcome: ok with the remote reference and a response summary, or an error message. */
    record Result(boolean ok, String externalRef, Map<String, Object> response, String error) {

        public static Result ok(String externalRef, Map<String, Object> response) {
            return new Result(true, externalRef, response, null);
        }

        public static Result failed(String error) {
            return new Result(false, null, Map.of(), error);
        }
    }
}
