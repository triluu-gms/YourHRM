package vn.yourhrm.core.api;

import java.util.UUID;

/**
 * Port for approving outside the web app (BR-CORE-059): a Zalo OA / ZNS sender or the mobile app's push service
 * implements it (SaaS channel delivery, not built yet). Core decides when a link is sent and authenticates its use;
 * the adapter only delivers. The message carries the process and step name and the signed one-time link, never the
 * request's content or amounts (BR-CORE-074).
 *
 * <p>An adapter is used only when it is deployed, {@link #available} for the tenant (subscription / OA configured) and
 * switched on by {@code yhrm.core.workflow.channels.<channel>.enabled=true} (the channel gate,
 * {@code ApprovalChannelGate}).
 */
public interface ApprovalChannelAdapter {

    /** {@code ZALO_LINK} or {@code MOBILE} (DDL {@code workflow_action_link_channel_ck}). */
    String channel();

    /** Can the tenant use this channel now (entitlement, OA linked, ...)? */
    boolean available(UUID tenantId);

    /**
     * Sends one approval link to a user; called after the task's transaction committed.
     *
     * @param link absolute URL of the public approval page with the signed link in its fragment
     */
    void sendApprovalLink(UUID tenantId, UUID userId, String processName, String stepName, String link);
}
