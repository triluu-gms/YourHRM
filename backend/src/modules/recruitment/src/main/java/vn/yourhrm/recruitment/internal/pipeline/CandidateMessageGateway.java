package vn.yourhrm.recruitment.internal.pipeline;

import java.util.UUID;

/**
 * Port to the channel that delivers a candidate message (BR-REC-030: e-mail, optionally SMS / Zalo OA). Core's
 * notification centre only reaches tenant users (no external address in Phase 1), so the delivery to a candidate's
 * own address goes through this port (D-rec-dev2-01). The default adapter {@link QueuedMessageGateway} sends nothing.
 * Implementations never log the address or the rendered text.
 */
public interface CandidateMessageGateway {

    record Outgoing(UUID tenantId, UUID messageId, String channel, String toAddress, String subject, String body) {
    }

    /** @param status QUEUED, SENT or FAILED */
    record Delivery(String status, String gatewayRef, String failureCode) {
    }

    Delivery send(Outgoing message);
}
