package vn.yourhrm.saas.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * The DPO approved a data subject request (process P12 step 2, BR-SAAS-081, CO-07): every module handler acts on it
 * (export, erasure ...). SaaS's own bus consumer {@code saas.DsrFanout} calls the registered
 * {@code DataSubjectRequestHandler}s and records each outcome in {@code fanout_status}; other consumers may react too.
 * Pointers only, never personal data values.
 *
 * @param requestType ACCESS, RECTIFY, ERASE, RESTRICT, OBJECT, PORTABILITY or WITHDRAW_CONSENT
 * @param modules     the module handlers expected to answer (keys of {@code fanout_status})
 */
public record DataSubjectRequestOpened(UUID tenantId, UUID requestId, String subjectType, UUID subjectId,
        String requestType, Instant dueAt, List<String> modules) implements SaasEvent {

    public static final String TYPE = "saas.DataSubjectRequestOpened";

    public DataSubjectRequestOpened {
        modules = modules == null ? List.of() : List.copyOf(modules);
    }

    @Override
    public String eventType() {
        return TYPE;
    }

    @Override
    public UUID legalEntityId() {
        return null;
    }

    @Override
    public String aggregateType() {
        return "data_subject_request";
    }

    @Override
    public UUID aggregateId() {
        return requestId;
    }

    @Override
    public LocalDate effectiveDate() {
        return null;
    }
}
