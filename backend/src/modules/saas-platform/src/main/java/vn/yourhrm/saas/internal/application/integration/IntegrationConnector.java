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

    /**
     * @param category ACCOUNTING, BANK, SOCIAL_INSURANCE, E_SIGNATURE, ...
     * @param stub     a certified-connector stub: it never calls the vendor (Phase 2 ships stubs only)
     */
    record Descriptor(String code, String category, String nameVi, String nameEn, String vendor, boolean stub,
            List<Field> configFields, List<Field> credentialFields, List<String> operations) {
    }

    /** What a call sees: the connection's settings and its decrypted credentials (in memory only). */
    record Context(UUID tenantId, UUID connectionId, UUID legalEntityId, Map<String, Object> config,
            Map<String, String> credentials) {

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
