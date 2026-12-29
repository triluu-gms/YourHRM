package vn.yourhrm.core.internal.application;

import java.sql.Timestamp;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.TreeSet;
import java.util.UUID;
import java.util.regex.Matcher;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.TransactionDefinition;
import org.springframework.transaction.annotation.Transactional;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.transaction.support.TransactionTemplate;
import org.springframework.web.util.HtmlUtils;
import vn.yourhrm.core.api.NotificationDeliveryStatus;
import vn.yourhrm.core.api.NotificationTemplateDefinition;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.internal.infra.AuditWriter;
import vn.yourhrm.shared.common.delivery.EmailDeliveryAdapter;
import vn.yourhrm.shared.common.delivery.MessageDeliveryAdapter;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The notification centre (BR-CORE-070/074, US-CORE-071/073/074). P1 channels: IN_APP (Core's inbox, delivered on
 * insert) and EMAIL (handed to the SaaS delivery adapter after commit; the adapter reports the status back). P2
 * (BR-SAAS-066): SMS, ZALO_ZNS and PUSH when the tenant switched the channel on for the event
 * ({@link MessageDeliveryAdapter}); the adapter resolves the destination itself and reports like e-mail.
 *
 * <p>BR-CORE-074 is enforced in three places: templates cannot carry sensitive or money placeholders
 * ({@link NotificationTemplateRegistry}), values are inserted as text (HTML-escaped in HTML bodies), and an attachment
 * is accepted only for an event registered as the payslip exception, only as a PDF the sender declares encrypted with
 * the recipient's own password, and only for a single recipient; every send of an attachment is audited with the
 * file hash.
 */
@Service
public class NotificationService implements Notifications, NotificationDeliveryStatus {

    private static final Logger log = LoggerFactory.getLogger(NotificationService.class);
    private static final Set<String> MODULES = Set.of("saas", "core", "hr", "att", "pay", "rec");
    private static final Set<String> REPORTED = Set.of("SENT", "DELIVERED", "OPENED", "FAILED", "BOUNCED",
            "SUPPRESSED");

    private final JdbcClient jdbc;
    private final NotificationTemplateRegistry templates;
    private final CoreAuthorizationService authz;
    private final ObjectProvider<EmailDeliveryAdapter> emailAdapter;
    private final ObjectProvider<MessageDeliveryAdapter> messageAdapter;
    private final NotificationStreams streams;
    private final AuditWriter audit;
    private final BusinessClock clock;
    private final TransactionTemplate afterCommitTx;
    private final String baseUrl;
    private final NotificationPreferenceService preferences;

    public NotificationService(JdbcClient jdbc, NotificationTemplateRegistry templates, CoreAuthorizationService authz,
            ObjectProvider<EmailDeliveryAdapter> emailAdapter, ObjectProvider<MessageDeliveryAdapter> messageAdapter,
            NotificationStreams streams, AuditWriter audit, BusinessClock clock,
            PlatformTransactionManager transactionManager,
            @Value("${yhrm.app.base-url:http://localhost:5173}") String baseUrl,
            NotificationPreferenceService preferences) {
        this.preferences = preferences;
        this.jdbc = jdbc;
        this.templates = templates;
        this.authz = authz;
        this.emailAdapter = emailAdapter;
        this.messageAdapter = messageAdapter;
        this.streams = streams;
        this.audit = audit;
        this.clock = clock;
        this.afterCommitTx = new TransactionTemplate(transactionManager);
        this.afterCommitTx.setPropagationBehavior(TransactionDefinition.PROPAGATION_REQUIRES_NEW);
        this.baseUrl = baseUrl.endsWith("/") ? baseUrl.substring(0, baseUrl.length() - 1) : baseUrl;
    }

    /** A recipient as needed for rendering and delivery. */
    private record Recipient(UUID id, String locale, String email, UUID employmentId) {
    }

    /** A rendered text. */
    record Rendered(UUID templateId, Integer templateVersion, String category, String subject, String body,
            String bodyFormat) {
    }

    // ================================================================================================ send

    @Override
    @Transactional
    public SendResult send(SendRequest r) {
        UUID tenant = TenantContext.current().tenantId();
        if (!MODULES.contains(r.sourceModule())) {
            throw ApiException.unprocessable("unknown-module", "Unknown source module " + r.sourceModule());
        }
        if (!templates.isRegistered(r.eventCode())) {
            throw ApiException.unprocessable("unknown-notification-event",
                    "No notification templates are registered for " + r.eventCode());
        }
        List<Recipient> recipients = recipients(tenant, r.recipients());
        checkAttachment(tenant, r, recipients);

        List<UUID> ids = new ArrayList<>();
        Set<UUID> deduplicated = new LinkedHashSet<>();
        for (Recipient to : recipients) {
            if (r.dedupeKey() != null && isDuplicate(tenant, to.id(), r.dedupeKey())) {
                deduplicated.add(to.id());
                continue;
            }
            UUID id = deliver(tenant, r, to);
            if (id != null) {
                ids.add(id);
            }
        }
        return new SendResult(ids, deduplicated);
    }

    /**
     * One recipient. BR-CORE-072: a recipient who switched a non-mandatory category off gets nothing (null); without
     * IN_APP the inbox item is kept archived (the record of the notification), without EMAIL no e-mail. BR-CORE-073:
     * a scheduled send is hidden / held until {@code scheduledAt}; e-mails of digest categories wait for the user's
     * digest time, other non-mandatory e-mails wait for the end of the user's quiet hours.
     */
    private UUID deliver(UUID tenant, SendRequest r, Recipient to) {
        Rendered inApp = render(r.eventCode(), "IN_APP", to.locale(), r.payload(), r.deepLink(), false)
                .orElseThrow(() -> new IllegalStateException("No IN_APP template for " + r.eventCode()));
        NotificationPreferenceService.Effective pref = preferences.effective(tenant, to.id(), inApp.category(),
                templates.find(r.eventCode(), "IN_APP", "vi-VN").map(NotificationTemplateDefinition::mandatory)
                        .orElse(false));
        if (pref.channels().isEmpty()) {
            return null;
        }
        Instant now = clock.now();
        Instant scheduled = r.scheduledAt() != null && r.scheduledAt().isAfter(now) ? r.scheduledAt() : null;
        boolean inAppOn = pref.channels().contains("IN_APP");
        UUID id = Ids.newId();
        Timestamp created = Timestamp.from(now);
        jdbc.sql("""
                        insert into core.notification (tenant_id, id, created_at, recipient_user_id, event_code, category,
                               source_module, source_ref_type, source_ref_id, template_id, template_version, title, body,
                               deep_link, dedupe_key, correlation_id, scheduled_at, archived_at)
                        values (:t, :id, :at, :to, :e, :cat, :m, :refType, :refId, :tpl, :tplv, :title, :body, :link,
                                :dedupe, :corr, :sched, :arch)""")
                .param("t", tenant).param("id", id).param("at", created).param("to", to.id())
                .param("e", r.eventCode()).param("cat", inApp.category()).param("m", r.sourceModule())
                .param("refType", r.sourceRefType()).param("refId", r.sourceRefId()).param("tpl", inApp.templateId())
                .param("tplv", inApp.templateVersion()).param("title", inApp.subject()).param("body", inApp.body())
                .param("link", r.deepLink()).param("dedupe", r.dedupeKey())
                .param("corr", TenantContext.current().requestId())
                .param("sched", scheduled == null ? null : Timestamp.from(scheduled))
                .param("arch", inAppOn ? null : created)
                .update();
        if (!inAppOn) {
            insertDelivery(tenant, id, created, "IN_APP", null, "SUPPRESSED", false, "opted-out", null, false, null);
        } else if (scheduled != null) {
            insertDelivery(tenant, id, created, "IN_APP", null, "QUEUED", false, null, scheduled, false, null);
        } else {
            insertDelivery(tenant, id, created, "IN_APP", null, "DELIVERED", false, null);
        }

        Optional<Rendered> email = render(r.eventCode(), "EMAIL", to.locale(), r.payload(), r.deepLink(), true);
        if (email.isPresent()) {
            boolean withAttachment = r.attachment() != null;
            if (!pref.channels().contains("EMAIL")) {
                insertDelivery(tenant, id, created, "EMAIL", null, "SUPPRESSED", false, "opted-out");
            } else if (to.email() == null || to.email().isBlank()) {
                UUID suppressed = insertDelivery(tenant, id, created, "EMAIL", null, "SUPPRESSED", false,
                        "No e-mail address");
                fallback(tenant, suppressed);
            } else {
                boolean digest = pref.digest() && !withAttachment;
                Instant due = scheduled;
                if (digest) {
                    due = DeliveryTiming.nextDigest(scheduled == null ? now : scheduled, pref.settings().digestTime());
                } else if (!bypassesQuietHours(tenant, r, inApp.category(), pref) && !withAttachment) {
                    Instant quietEnd = DeliveryTiming.endOfQuietHours(scheduled == null ? now : scheduled,
                            pref.settings().quietFrom(), pref.settings().quietTo());
                    if (quietEnd != null) {
                        due = quietEnd;
                    }
                }
                UUID deliveryId = insertDelivery(tenant, id, created, "EMAIL", mask(to.email()), "QUEUED",
                        withAttachment, null, due, digest, null);
                if (withAttachment) {
                    audit.append(new AuditWriter.Event(tenant, "USER", TenantContext.current().userAccountId(), null,
                            null, "NOTIFICATION_ATTACHMENT_SENT", "notification", id, null, Map.of(
                                    "recipient", to.id().toString(), "documentId",
                                    r.attachment().documentId().toString(), "sha256", r.attachment().sha256(),
                                    "eventCode", r.eventCode()), false));
                }
                if (due == null) {
                    Rendered mail = email.get();
                    EmailDeliveryAdapter.Attachment file = withAttachment ? new EmailDeliveryAdapter.Attachment(
                            r.attachment().documentId(), r.attachment().fileName(), r.attachment().mediaType(),
                            r.attachment().sha256()) : null;
                    afterCommit(() -> dispatchEmail(tenant, deliveryId, to.email(), mail.subject(), mail.body(),
                            mail.bodyFormat(), file));
                }
            }
        }
        // SaaS P2 channels (SMS / ZNS / push, BR-SAAS-066). P2C Dev1 (BR-CORE-073, CORE-P2-14): a scheduled send is
        // held until it is due and a non-mandatory one waits for the end of the recipient's quiet hours, like e-mail;
        // dispatchDue() hands them over then.
        Instant messagesDue = scheduled;
        if (!bypassesQuietHours(tenant, r, inApp.category(), pref)) {
            Instant quietEnd = DeliveryTiming.endOfQuietHours(scheduled == null ? now : scheduled,
                    pref.settings().quietFrom(), pref.settings().quietTo());
            if (quietEnd != null) {
                messagesDue = quietEnd;
            }
        }
        deliverMessages(tenant, r, to, id, created, inApp, messagesDue);
        if (inAppOn && scheduled == null) {
            UUID recipient = to.id();
            afterCommit(() -> streams.push(tenant, recipient, id, inApp.subject()));
        }
        return id;
    }

    /**
     * CORE-P2-14: which e-mails ignore the recipient's quiet hours. SECURITY and PAYSLIP always, an event registered
     * {@code mandatory} in another category always; a WORKFLOW notification only when it is about a workflow task
     * that has an SLA (or is overdue, which needs one). Inside WORKFLOW the template's {@code mandatory} flag does not
     * count: Core flags all its workflow templates mandatory so they cannot be switched off (BR-CORE-072), which is
     * unchanged; only the timing is. Ordinary approval mails wait for the end of the quiet window like any other mail.
     */
    boolean bypassesQuietHours(UUID tenant, SendRequest r, String category,
            NotificationPreferenceService.Effective pref) {
        if (!pref.mandatory()) {
            return false;
        }
        if (!NotificationPreferenceService.WORKFLOW.equals(category)) {
            return true;
        }
        return CoreNotificationTemplates.TASK_OVERDUE.equals(r.eventCode()) || workflowTaskHasSla(tenant, r);
    }

    private boolean workflowTaskHasSla(UUID tenant, SendRequest r) {
        if (!"core.workflow_task".equals(r.sourceRefType()) || r.sourceRefId() == null) {
            return false;
        }
        return jdbc.sql("select due_at is not null from core.workflow_task where tenant_id = :t and id = :id")
                .param("t", tenant).param("id", r.sourceRefId()).query(Boolean.class).optional().orElse(false);
    }

    // ================================================================================================ BR-CORE-073

    /**
     * Channel fallback: when a delivery failed (or could not leave: no address), the recipient's fallback channel is
     * tried once (default IN_APP for an external channel). IN_APP brings an opted-out inbox item back; EMAIL is handed
     * to the adapter; PUSH / ZALO_ZNS / SMS go to SaaS's {@link MessageDeliveryAdapter} (P2C Dev1), held until the
     * end of the quiet hours unless the category is mandatory, and are recorded SUPPRESSED only without an adapter.
     */
    void fallback(UUID tenant, UUID failedDeliveryId) {
        record Failed(String channel, UUID notificationId, Timestamp notificationCreated, UUID recipient,
                boolean archived, String title, String body, String link, String email, String eventCode,
                String category, String locale, UUID employmentId) {
        }
        Optional<Failed> f = jdbc.sql("""
                        select d.channel, d.notification_id, d.notification_created_at, n.recipient_user_id,
                               n.archived_at is not null, n.title, n.body, n.deep_link, u.email, n.event_code,
                               n.category, u.locale, u.employment_id
                          from core.notification_delivery d
                          join core.notification n on n.tenant_id = d.tenant_id and n.id = d.notification_id
                                                  and n.created_at = d.notification_created_at
                          join core.user_account u on u.tenant_id = n.tenant_id and u.id = n.recipient_user_id
                         where d.tenant_id = :t and d.id = :id and d.has_attachment = false""")
                .param("t", tenant).param("id", failedDeliveryId)
                .query((rs, n) -> new Failed(rs.getString(1), rs.getObject(2, UUID.class), rs.getTimestamp(3),
                        rs.getObject(4, UUID.class), rs.getBoolean(5), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getString(9), rs.getString(10), rs.getString(11), rs.getString(12),
                        rs.getObject(13, UUID.class)))
                .optional();
        if (f.isEmpty()) {
            return;
        }
        Failed d = f.get();
        String configured = preferences.settings(tenant, d.recipient()).fallbackChannel();
        String channel = configured != null ? configured : ("IN_APP".equals(d.channel()) ? null : "IN_APP");
        if (channel == null || channel.equals(d.channel())) {
            return;
        }
        boolean done = jdbc.sql("""
                        select exists (select 1 from core.notification_delivery
                                        where tenant_id = :t and fallback_of_delivery_id = :id)""")
                .param("t", tenant).param("id", failedDeliveryId).query(Boolean.class).single();
        if (done) {
            return;
        }
        switch (channel) {
            case "IN_APP" -> {
                if (!d.archived()) {
                    return; // already in the inbox
                }
                jdbc.sql("""
                                update core.notification set archived_at = null
                                 where tenant_id = :t and id = :id and created_at = :at""")
                        .param("t", tenant).param("id", d.notificationId()).param("at", d.notificationCreated())
                        .update();
                insertDelivery(tenant, d.notificationId(), d.notificationCreated(), "IN_APP", null, "DELIVERED",
                        false, null, null, false, failedDeliveryId);
                UUID recipient = d.recipient();
                afterCommit(() -> streams.push(tenant, recipient, d.notificationId(), d.title()));
            }
            case "EMAIL" -> {
                if (d.email() == null || d.email().isBlank()) {
                    return;
                }
                UUID id = insertDelivery(tenant, d.notificationId(), d.notificationCreated(), "EMAIL", mask(d.email()),
                        "QUEUED", false, null, null, false, failedDeliveryId);
                String body = d.body() + (d.link() == null ? "" : "\n\n" + baseUrl + d.link());
                afterCommit(() -> dispatchEmail(tenant, id, d.email(), d.title(), body, "TEXT", null));
            }
            default -> { // P2C Dev1: PUSH / ZALO_ZNS / SMS through the SaaS adapter (BR-CORE-073, R2-02 §5 #14)
                MessageDeliveryAdapter adapter = messageAdapter.getIfAvailable();
                if (adapter == null) {
                    insertDelivery(tenant, d.notificationId(), d.notificationCreated(), channel, null, "SUPPRESSED",
                            false, "No delivery adapter for " + channel, null, false, failedDeliveryId);
                    return;
                }
                boolean mandatory = templateMandatory(d.eventCode(), d.locale());
                NotificationPreferenceService.Effective pref = preferences.effective(tenant, d.recipient(),
                        d.category(), mandatory);
                Instant due = pref.mandatory() ? null
                        : DeliveryTiming.endOfQuietHours(clock.now(), pref.settings().quietFrom(),
                                pref.settings().quietTo());
                UUID id = insertDelivery(tenant, d.notificationId(), d.notificationCreated(), channel, null, "QUEUED",
                        false, null, due, false, failedDeliveryId);
                if (due == null) {
                    MessageDeliveryAdapter.Message m = new MessageDeliveryAdapter.Message(channel, d.recipient(),
                            d.employmentId(), d.locale(), d.eventCode(), d.category(), mandatory, d.title(), d.link());
                    afterCommit(() -> dispatchMessage(adapter, tenant, id, m));
                }
            }
        }
    }

    /**
     * Hands over what became due (scheduled sends, the end of quiet hours, digests) for the bound tenant. Run every
     * minute by the scheduler; idempotent (a delivery is handed over once, marked {@code dispatched_at}).
     *
     * @return number of deliveries handled
     */
    @Transactional
    public int dispatchDue() {
        UUID tenant = TenantContext.current().tenantId();
        Timestamp now = Timestamp.from(clock.now());
        // 1. scheduled in-app items become visible
        record InApp(UUID id, UUID notificationId, UUID recipient, String title) {
        }
        List<InApp> inApp = jdbc.sql("""
                        select d.id, d.notification_id, n.recipient_user_id, n.title
                          from core.notification_delivery d
                          join core.notification n on n.tenant_id = d.tenant_id and n.id = d.notification_id
                                                  and n.created_at = d.notification_created_at
                         where d.tenant_id = :t and d.channel = 'IN_APP' and d.status = 'QUEUED'
                           and d.scheduled_for <= :now""")
                .param("t", tenant).param("now", now)
                .query((rs, n) -> new InApp(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class),
                        rs.getObject(3, UUID.class), rs.getString(4)))
                .list();
        for (InApp i : inApp) {
            jdbc.sql("""
                            update core.notification_delivery set status = 'DELIVERED', delivered_at = :now,
                                   dispatched_at = :now, updated_at = now() where tenant_id = :t and id = :id""")
                    .param("now", now).param("t", tenant).param("id", i.id()).update();
            afterCommit(() -> streams.push(tenant, i.recipient(), i.notificationId(), i.title()));
        }
        // 2. single e-mails due
        record Mail(UUID id, UUID recipient, String locale, String email, String title, String body, String link,
                boolean digest) {
        }
        List<Mail> due = jdbc.sql("""
                        select d.id, n.recipient_user_id, u.locale, u.email, n.title, n.body, n.deep_link, d.digest
                          from core.notification_delivery d
                          join core.notification n on n.tenant_id = d.tenant_id and n.id = d.notification_id
                                                  and n.created_at = d.notification_created_at
                          join core.user_account u on u.tenant_id = n.tenant_id and u.id = n.recipient_user_id
                         where d.tenant_id = :t and d.channel = 'EMAIL' and d.status = 'QUEUED'
                           and d.dispatched_at is null and d.scheduled_for <= :now and d.has_attachment = false
                         order by n.recipient_user_id, d.created_at""")
                .param("t", tenant).param("now", now)
                .query((rs, n) -> new Mail(rs.getObject(1, UUID.class), rs.getObject(2, UUID.class), rs.getString(3),
                        rs.getString(4), rs.getString(5), rs.getString(6), rs.getString(7), rs.getBoolean(8)))
                .list();
        Map<UUID, List<Mail>> digests = new LinkedHashMap<>();
        int handled = inApp.size();
        for (Mail m : due) {
            jdbc.sql("""
                            update core.notification_delivery set dispatched_at = :now, updated_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("now", now).param("t", tenant).param("id", m.id()).update();
            handled++;
            if (m.digest()) {
                digests.computeIfAbsent(m.recipient(), k -> new ArrayList<>()).add(m);
                continue;
            }
            if (m.email() == null || m.email().isBlank()) {
                continue;
            }
            String body = m.body() + (m.link() == null ? "" : "\n\n" + baseUrl + m.link());
            afterCommit(() -> dispatchEmail(tenant, m.id(), m.email(), m.title(), body, "TEXT", null));
        }
        // 3. one digest e-mail per recipient; the first delivery carries it, the others are marked SENT with it
        digests.forEach((recipient, items) -> {
            Mail carrier = items.getFirst();
            if (carrier.email() == null || carrier.email().isBlank()) {
                return;
            }
            StringBuilder list = new StringBuilder();
            for (Mail m : items) {
                list.append("- ").append(m.title());
                if (m.link() != null) {
                    list.append(" (").append(baseUrl).append(m.link()).append(")");
                }
                list.append('\n');
            }
            Optional<Rendered> mail = render(AccessConfigCatalogues.EVENT_DIGEST, "EMAIL", carrier.locale(),
                    Map.of("count", items.size(), "items", list.toString().strip()), "/notifications", true);
            if (mail.isEmpty()) {
                return;
            }
            for (Mail m : items.subList(1, items.size())) {
                jdbc.sql("""
                                update core.notification_delivery set status = 'SENT', sent_at = :now,
                                       provider_message_id = :p, updated_at = now() where tenant_id = :t and id = :id""")
                        .param("now", now).param("p", "digest:" + carrier.id()).param("t", tenant).param("id", m.id())
                        .update();
            }
            Rendered r = mail.get();
            afterCommit(() -> dispatchEmail(tenant, carrier.id(), carrier.email(), r.subject(), r.body(),
                    r.bodyFormat(), null));
        });
        // 4. P2C Dev1: SMS / ZNS / push held for a scheduled send or the end of the quiet hours (BR-CORE-073)
        handled += dispatchDueMessages(tenant, now);
        return handled;
    }

    private int dispatchDueMessages(UUID tenant, Timestamp now) {
        record Due(UUID id, String channel, UUID recipient, UUID employmentId, String locale, String eventCode,
                String category, String title, String link) {
        }
        List<Due> due = jdbc.sql("""
                        select d.id, d.channel, n.recipient_user_id, u.employment_id, u.locale, n.event_code,
                               n.category, n.title, n.deep_link
                          from core.notification_delivery d
                          join core.notification n on n.tenant_id = d.tenant_id and n.id = d.notification_id
                                                  and n.created_at = d.notification_created_at
                          join core.user_account u on u.tenant_id = n.tenant_id and u.id = n.recipient_user_id
                         where d.tenant_id = :t and d.channel in ('PUSH', 'ZALO_ZNS', 'SMS') and d.status = 'QUEUED'
                           and d.dispatched_at is null and d.scheduled_for <= :now
                         order by d.created_at""")
                .param("t", tenant).param("now", now)
                .query((rs, n) -> new Due(rs.getObject(1, UUID.class), rs.getString(2), rs.getObject(3, UUID.class),
                        rs.getObject(4, UUID.class), rs.getString(5), rs.getString(6), rs.getString(7),
                        rs.getString(8), rs.getString(9)))
                .list();
        MessageDeliveryAdapter adapter = messageAdapter.getIfAvailable();
        for (Due m : due) {
            jdbc.sql("""
                            update core.notification_delivery set dispatched_at = :now, updated_at = now(),
                                   status = case when :none then 'SUPPRESSED' else status end,
                                   last_error = case when :none then :err else last_error end
                             where tenant_id = :t and id = :id""")
                    .param("now", now).param("none", adapter == null)
                    .param("err", "No delivery adapter for " + m.channel()).param("t", tenant).param("id", m.id())
                    .update();
            if (adapter != null) {
                MessageDeliveryAdapter.Message msg = new MessageDeliveryAdapter.Message(m.channel(), m.recipient(),
                        m.employmentId(), m.locale(), m.eventCode(), m.category(),
                        templateMandatory(m.eventCode(), m.locale()), m.title(), m.link());
                afterCommit(() -> dispatchMessage(adapter, tenant, m.id(), msg));
            }
        }
        return due.size();
    }

    private boolean templateMandatory(String eventCode, String locale) {
        return templates.find(eventCode, "IN_APP", locale == null ? "vi-VN" : locale)
                .map(NotificationTemplateDefinition::mandatory).orElse(false);
    }

    /**
     * P2 channels switched on by the tenant for the event (BR-SAAS-066): one QUEUED delivery each, sent after commit,
     * or held until {@code due} (scheduled send / end of quiet hours) for {@link #dispatchDue()}.
     */
    private void deliverMessages(UUID tenant, SendRequest r, Recipient to, UUID id, Timestamp created, Rendered inApp,
            Instant due) {
        MessageDeliveryAdapter adapter = messageAdapter.getIfAvailable();
        if (adapter == null) {
            return;
        }
        Set<String> channels = adapter.channelsFor(tenant, r.eventCode());
        if (channels.isEmpty()) {
            return;
        }
        boolean mandatory = templates.find(r.eventCode(), "IN_APP", to.locale())
                .map(NotificationTemplateDefinition::mandatory).orElse(false);
        for (String channel : new TreeSet<>(channels)) {
            UUID deliveryId = insertDelivery(tenant, id, created, channel, null, "QUEUED", false, null, due, false,
                    null);
            if (due != null) {
                continue;
            }
            MessageDeliveryAdapter.Message m = new MessageDeliveryAdapter.Message(channel, to.id(), to.employmentId(),
                    to.locale(), r.eventCode(), inApp.category(), mandatory, inApp.subject(), r.deepLink());
            afterCommit(() -> dispatchMessage(adapter, tenant, deliveryId, m));
        }
    }

    private void dispatchMessage(MessageDeliveryAdapter adapter, UUID tenant, UUID deliveryId,
            MessageDeliveryAdapter.Message m) {
        try {
            MessageDeliveryAdapter.Enqueued q = adapter.enqueue(tenant, deliveryId, m);
            afterCommitTx.executeWithoutResult(s -> jdbc.sql("""
                            update core.notification_delivery set adapter_job_id = :j, attempts = attempts + 1,
                                   status = case when cast(:reason as text) is null then status else 'SUPPRESSED' end,
                                   last_error = coalesce(cast(:reason as text), last_error), updated_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("j", q.jobId()).param("reason", q.suppressedReason()).param("t", tenant)
                    .param("id", deliveryId).update());
        } catch (RuntimeException e) {
            log.warn("{} delivery {} could not be queued", m.channel(), deliveryId, e);
            afterCommitTx.executeWithoutResult(s -> jdbc.sql("""
                            update core.notification_delivery set status = 'FAILED', failed_at = now(), last_error = :e,
                                   attempts = attempts + 1, updated_at = now() where tenant_id = :t and id = :id""")
                    .param("e", String.valueOf(e.getMessage())).param("t", tenant).param("id", deliveryId).update());
        }
    }

    /** Hands one e-mail to the SaaS adapter (after commit, so a rolled-back change never sends anything). */
    private void dispatchEmail(UUID tenant, UUID deliveryId, String to, String subject, String body, String format,
            EmailDeliveryAdapter.Attachment attachment) {
        EmailDeliveryAdapter adapter = emailAdapter.getIfAvailable();
        if (adapter == null) {
            log.debug("No e-mail delivery adapter; delivery {} stays QUEUED", deliveryId);
            return;
        }
        try {
            UUID job = adapter.enqueue(tenant, deliveryId, to, subject, body, format, attachment);
            afterCommitTx.executeWithoutResult(s -> jdbc.sql("""
                            update core.notification_delivery set adapter_job_id = :j, attempts = attempts + 1,
                                   dispatched_at = coalesce(dispatched_at, now()), updated_at = now()
                             where tenant_id = :t and id = :id""")
                    .param("j", job).param("t", tenant).param("id", deliveryId).update());
        } catch (RuntimeException e) {
            log.warn("E-mail delivery {} could not be queued", deliveryId, e);
            afterCommitTx.executeWithoutResult(s -> jdbc.sql("""
                            update core.notification_delivery set status = 'FAILED', failed_at = now(), last_error = :e,
                                   attempts = attempts + 1, dispatched_at = coalesce(dispatched_at, now()),
                                   updated_at = now() where tenant_id = :t and id = :id""")
                    .param("e", String.valueOf(e.getMessage())).param("t", tenant).param("id", deliveryId).update());
            afterCommitTx.executeWithoutResult(s -> fallback(tenant, deliveryId));
        }
    }

    // ================================================================================================ status & resend

    @Override
    @Transactional
    public void report(UUID deliveryId, String status, String providerMessageId, String error) {
        if (!REPORTED.contains(status)) {
            throw ApiException.unprocessable("invalid-delivery-status", "Unknown delivery status " + status);
        }
        int updated = jdbc.sql("""
                        update core.notification_delivery
                           set status = :s, provider_message_id = coalesce(:p, provider_message_id),
                               last_error = case when :s in ('FAILED', 'BOUNCED', 'SUPPRESSED') then :e
                                                 else last_error end,
                               sent_at = case when :s = 'SENT' then now() else sent_at end,
                               delivered_at = case when :s = 'DELIVERED' then now() else delivered_at end,
                               opened_at = case when :s = 'OPENED' then now() else opened_at end,
                               failed_at = case when :s in ('FAILED', 'BOUNCED') then now() else failed_at end,
                               updated_at = now()
                         where tenant_id = :t and id = :id""")
                .param("s", status).param("p", providerMessageId).param("e", error)
                .param("t", TenantContext.current().tenantId()).param("id", deliveryId).update();
        if (updated == 0) {
            throw ApiException.notFound("Notification delivery", deliveryId);
        }
        if ("FAILED".equals(status) || "BOUNCED".equals(status)) {
            fallback(TenantContext.current().tenantId(), deliveryId);
        }
    }

    /**
     * Sends a failed / bounced e-mail again (US-CORE-073), from the notification's own (already safe) text plus its
     * deep link. Deliveries that carried an attachment are resent by their source module (payroll), which audits it.
     */
    @Transactional
    public void resend(UUID deliveryId) {
        UUID tenant = TenantContext.current().tenantId();
        record Row(String channel, String status, boolean attachment, String title, String body, String link,
                String email) {
        }
        Row d = jdbc.sql("""
                        select d.channel, d.status, d.has_attachment, n.title, n.body, n.deep_link, u.email
                          from core.notification_delivery d
                          join core.notification n on n.tenant_id = d.tenant_id and n.id = d.notification_id
                                                  and n.created_at = d.notification_created_at
                          join core.user_account u on u.tenant_id = n.tenant_id and u.id = n.recipient_user_id
                         where d.tenant_id = :t and d.id = :id""")
                .param("t", tenant).param("id", deliveryId)
                .query((rs, n) -> new Row(rs.getString(1), rs.getString(2), rs.getBoolean(3), rs.getString(4),
                        rs.getString(5), rs.getString(6), rs.getString(7)))
                .optional().orElseThrow(() -> ApiException.notFound("Notification delivery", deliveryId));
        if (!"EMAIL".equals(d.channel()) || !Set.of("FAILED", "BOUNCED", "QUEUED", "SUPPRESSED").contains(d.status())) {
            throw ApiException.conflict("not-resendable", "Only e-mails that failed, bounced or never left can be resent");
        }
        if (d.attachment()) {
            throw ApiException.conflict("resend-from-source",
                    "An e-mail with an attachment is resent by its source module (e.g. payroll re-publishes the payslip)");
        }
        if (d.email() == null || d.email().isBlank()) {
            throw ApiException.unprocessable("no-email-address", "The recipient has no e-mail address");
        }
        jdbc.sql("""
                        update core.notification_delivery set status = 'QUEUED', destination_masked = :dest, last_error = null,
                               failed_at = null, scheduled_for = null, updated_at = now()
                         where tenant_id = :t and id = :id""")
                .param("dest", mask(d.email())).param("t", tenant).param("id", deliveryId).update();
        String body = d.body() + (d.link() == null ? "" : "\n\n" + baseUrl + d.link());
        afterCommit(() -> dispatchEmail(tenant, deliveryId, d.email(), d.title(), body, "TEXT", null));
    }

    // ================================================================================================ rendering

    /**
     * Renders an event's template for a channel in the recipient's locale (vi-VN fallback). A row of the effective
     * template view (platform hot-fix now, tenant override in P2) wins over the code template.
     */
    Optional<Rendered> render(String eventCode, String channel, String locale, Map<String, Object> payload,
            String deepLink, boolean absoluteLink) {
        Optional<NotificationTemplateDefinition> code = templates.find(eventCode, channel, locale);
        if (code.isEmpty()) {
            return Optional.empty();
        }
        NotificationTemplateDefinition t = code.get();
        record Db(UUID id, int version, String subject, String body, String format) {
        }
        Optional<Db> db = jdbc.sql("""
                        select id, template_version, subject, body, body_format from core.v_notification_template_effective
                         where event_code = :e and channel = :c and locale in (:req, :l)
                         order by (locale = :req) desc limit 1""")
                .param("e", eventCode).param("c", channel).param("l", t.locale())
                .param("req", locale == null ? t.locale() : locale)
                .query((rs, n) -> new Db(rs.getObject(1, UUID.class), rs.getInt(2), rs.getString(3), rs.getString(4),
                        rs.getString(5)))
                .optional();
        String subject = db.map(Db::subject).orElse(t.subject());
        String body = db.map(Db::body).orElse(t.body());
        String format = db.map(Db::format).orElse(t.bodyFormat());
        Map<String, Object> values = new LinkedHashMap<>(payload);
        values.put("deepLink", deepLink == null ? "" : (absoluteLink ? baseUrl + deepLink : deepLink));
        return Optional.of(new Rendered(db.map(Db::id).orElse(null), db.map(Db::version).orElse(null), t.category(),
                fill(subject, values, false), fill(body, values, "HTML".equals(format)), format));
    }

    static String fill(String text, Map<String, Object> values, boolean html) {
        if (text == null) {
            return null;
        }
        Matcher m = NotificationTemplateRegistry.PLACEHOLDER.matcher(text);
        StringBuilder out = new StringBuilder();
        while (m.find()) {
            Object v = values.get(m.group(1));
            if (v == null) {
                throw ApiException.unprocessable("missing-placeholder-value",
                        "No value for placeholder {{" + m.group(1) + "}}");
            }
            String s = String.valueOf(v);
            m.appendReplacement(out, Matcher.quoteReplacement(html ? HtmlUtils.htmlEscape(s) : s));
        }
        m.appendTail(out);
        return out.toString();
    }

    // ================================================================================================ helpers

    /** Listed users plus audiences (authorisation service), existing and able to sign in, in a stable order. */
    private List<Recipient> recipients(UUID tenant, Recipients spec) {
        Set<UUID> ids = new TreeSet<>(spec.userIds());
        LocalDate today = clock.today();
        for (Audience a : spec.audiences()) {
            if (a.permission() != null) {
                ids.addAll(authz.usersWhoCan(a.permission(), a.target(), today));
            } else if (a.roleCode() != null) {
                ids.addAll(authz.usersWithRoleCovering(a.roleCode(), a.target(), today));
            } else if (a.employmentId() != null) {
                ids.addAll(jdbc.sql("""
                                select id from core.user_account where tenant_id = :t and employment_id = :e""")
                        .param("t", tenant).param("e", a.employmentId()).query(UUID.class).list());
            }
        }
        if (ids.isEmpty()) {
            return List.of();
        }
        return jdbc.sql("""
                        select id, locale, email, employment_id from core.user_account
                         where tenant_id = :t and id in (:ids) and status in ('ACTIVE', 'FORMER_EMPLOYEE')
                           and (expires_at is null or expires_at > now())
                         order by id""")
                .param("t", tenant).param("ids", List.copyOf(ids))
                .query((rs, n) -> new Recipient(rs.getObject(1, UUID.class), rs.getString(2), rs.getString(3),
                        rs.getObject(4, UUID.class)))
                .list();
    }

    private void checkAttachment(UUID tenant, SendRequest r, List<Recipient> recipients) {
        Attachment a = r.attachment();
        if (a == null) {
            return;
        }
        boolean allowed = templates.all().stream().anyMatch(t -> t.eventCode().equals(r.eventCode())
                && "EMAIL".equals(t.channel()) && t.attachmentAllowed());
        if (!allowed) {
            throw ApiException.unprocessable("attachment-not-allowed",
                    r.eventCode() + " may not carry attachments; send a deep link (BR-CORE-074)");
        }
        if (!a.encryptedWithRecipientPassword() || !"application/pdf".equals(a.mediaType())) {
            throw ApiException.unprocessable("attachment-not-encrypted",
                    "Only a PDF protected with the employee's own password may be attached (R2-17)");
        }
        if (recipients.size() != 1) {
            throw ApiException.unprocessable("attachment-single-recipient",
                    "A protected attachment is personal: send it to exactly one recipient");
        }
        if (a.sha256() == null || a.sha256().isBlank() || !jdbc.sql("""
                        select exists (select 1 from core.document where tenant_id = :t and id = :id and status = 'ACTIVE')""")
                .param("t", tenant).param("id", a.documentId()).query(Boolean.class).single()) {
            throw ApiException.unprocessable("unknown-document", "Attachment " + a.documentId() + " not found");
        }
    }

    /** BR-CORE-073 de-duplication within 24 hours, serialised per (recipient, key). */
    private boolean isDuplicate(UUID tenant, UUID recipient, String key) {
        jdbc.sql("select pg_advisory_xact_lock(hashtextextended(cast(:t as text) || ':' || cast(:u as text) || ':' || :k, 0))")
                .param("t", tenant).param("u", recipient).param("k", key).query((rs, n) -> 1).single();
        return jdbc.sql("""
                        select exists (select 1 from core.notification where tenant_id = :t and recipient_user_id = :u
                                          and dedupe_key = :k and created_at > now() - interval '24 hours')""")
                .param("t", tenant).param("u", recipient).param("k", key).query(Boolean.class).single();
    }

    private UUID insertDelivery(UUID tenant, UUID notificationId, Timestamp notificationCreated, String channel,
            String destination, String status, boolean attachment, String error) {
        return insertDelivery(tenant, notificationId, notificationCreated, channel, destination, status, attachment,
                error, null, false, null);
    }

    UUID insertDelivery(UUID tenant, UUID notificationId, Timestamp notificationCreated, String channel,
            String destination, String status, boolean attachment, String error, Instant scheduledFor,
            boolean digest, UUID fallbackOf) {
        UUID id = Ids.newId();
        jdbc.sql("""
                        insert into core.notification_delivery (tenant_id, id, created_at, notification_id,
                               notification_created_at, channel, destination_masked, status, has_attachment, last_error,
                               delivered_at, scheduled_for, digest, fallback_of_delivery_id)
                        values (:t, :id, :at, :n, :nat, :c, :dest, :s, :att, :err,
                                case when :s = 'DELIVERED' then cast(:now as timestamptz) end, :sched, :digest, :fb)""")
                .param("t", tenant).param("id", id).param("at", notificationCreated).param("n", notificationId)
                .param("nat", notificationCreated).param("c", channel).param("dest", destination).param("s", status)
                .param("att", attachment).param("err", error).param("now", Timestamp.from(clock.now()))
                .param("sched", scheduledFor == null ? null : Timestamp.from(scheduledFor)).param("digest", digest)
                .param("fb", fallbackOf)
                .update();
        return id;
    }

    /** n***@acme.vn */
    static String mask(String email) {
        int at = email.indexOf('@');
        if (at <= 1) {
            return "***" + (at >= 0 ? email.substring(at) : "");
        }
        return email.charAt(0) + "***" + email.substring(at);
    }

    /**
     * Runs a side effect after the commit, best effort: the change is already committed, so a failing push or e-mail
     * hand-off is logged and never turns the caller's response into an error, nor skips the other after-commit
     * synchronisations of the transaction (FE-BUG-002).
     */
    static void afterCommit(Runnable action) {
        Runnable safe = () -> {
            try {
                action.run();
            } catch (RuntimeException e) {
                log.warn("After-commit notification side effect failed (ignored): {}", e.toString());
            }
        };
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    safe.run();
                }
            });
        } else {
            safe.run();
        }
    }
}
