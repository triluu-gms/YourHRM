package vn.yourhrm.saas.internal.application.support;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.boot.context.properties.ConfigurationProperties;
import org.springframework.boot.context.properties.EnableConfigurationProperties;
import org.springframework.stereotype.Service;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformTransactional;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.support.SupportTicketStore;
import vn.yourhrm.saas.internal.infra.support.SupportTicketStore.Event;
import vn.yourhrm.saas.internal.infra.support.SupportTicketStore.Ticket;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.RequestOrigin;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * In-app support tickets (US-SAAS-074, NFR-SAAS-020, BR-SAAS-033): a tenant user opens a ticket with severity,
 * module, description and language; the server attaches the tenant context (tenant, reporter, request id, plus the
 * page / app version / browser the client sends; never personal data) and starts the SLA clock from
 * {@code yhrm.saas.support.sla.<severity>} (first response and resolution targets, wall-clock; the business-hours
 * calendar per plan is a service-process decision). The ticket number ({@code SUP-yyyy-nnnnnn}) is what a support
 * grant quotes. The vendor desk ({@code PLATFORM_OPS}) answers and moves the status; the tenant's ticket viewers are
 * notified. Every operator action is in the platform audit chain.
 */
@Service
@EnableConfigurationProperties(SupportTicketService.SlaTargets.class)
public class SupportTicketService {

    @ConfigurationProperties(prefix = "yhrm.saas.support")
    public record SlaTargets(Map<String, Target> sla) {

        public record Target(Duration firstResponse, Duration resolution) {
        }

        public SlaTargets {
            Map<String, Target> m = new LinkedHashMap<>();
            m.put("S1", new Target(Duration.ofHours(1), Duration.ofHours(8)));
            m.put("S2", new Target(Duration.ofHours(4), Duration.ofHours(24)));
            m.put("S3", new Target(Duration.ofHours(8), Duration.ofHours(72)));
            m.put("S4", new Target(Duration.ofHours(24), Duration.ofHours(120)));
            if (sla != null) {
                m.putAll(sla);
            }
            sla = Map.copyOf(m);
        }
    }

    public record NewTicket(String severity, String moduleCode, String subject, String description, String locale,
            Map<String, Object> context) {
    }

    public record Comment(String body) {
    }

    public record StatusChange(String status, String comment) {
    }

    /** A ticket with its SLA clock: a target is breached when missed, or still open past its due time. */
    public record TicketView(Ticket ticket, boolean firstResponseBreached, boolean resolutionBreached,
            List<Event> events) {
    }

    private static final Set<String> SEVERITIES = Set.of("S1", "S2", "S3", "S4");
    private static final Set<String> MODULES = Set.of("saas", "core", "hr", "att", "pay", "rec");
    private static final Set<String> CONTEXT_KEYS = Set.of("page", "appVersion", "browser", "legalEntityId");
    private static final Set<String> OPERATOR_STATUSES = Set.of("IN_PROGRESS", "WAITING_CUSTOMER", "RESOLVED",
            "CLOSED");

    private final SupportTicketStore store;
    private final SlaTargets sla;
    private final PlatformAudit audit;
    private final ObjectProvider<TenantNotices> notices;
    private final BusinessClock clock;
    private final JsonMapper json;

    public SupportTicketService(SupportTicketStore store, SlaTargets sla, PlatformAudit audit,
            ObjectProvider<TenantNotices> notices, BusinessClock clock, JsonMapper json) {
        this.store = store;
        this.sla = sla;
        this.audit = audit;
        this.notices = notices;
        this.clock = clock;
        this.json = json;
    }

    // ---------------------------------------------------------------- tenant

    @SaasTransactional
    public TicketView open(NewTicket t) {
        if (t == null || t.severity() == null || !SEVERITIES.contains(t.severity())) {
            throw ApiException.unprocessable("invalid-severity", "severity is S1, S2, S3 or S4");
        }
        if (t.moduleCode() == null || !MODULES.contains(t.moduleCode())) {
            throw ApiException.unprocessable("invalid-module", "moduleCode is one of " + MODULES);
        }
        if (blank(t.subject()) || blank(t.description())) {
            throw ApiException.unprocessable("description-required", "subject and description are required");
        }
        String locale = t.locale() == null ? "vi-VN" : t.locale();
        if (!Set.of("vi-VN", "en-US").contains(locale)) {
            throw ApiException.unprocessable("invalid-locale", "locale is vi-VN or en-US");
        }
        TenantContext ctx = TenantContext.current();
        Map<String, Object> context = new LinkedHashMap<>();
        if (t.context() != null) {
            t.context().forEach((k, v) -> {
                if (CONTEXT_KEYS.contains(k) && v != null) {
                    String s = v.toString();
                    context.put(k, s.length() > 200 ? s.substring(0, 200) : s);
                }
            });
        }
        context.put("tenantId", ctx.tenantId().toString());
        context.put("reportedBy", String.valueOf(ctx.userAccountId()));
        RequestOrigin.optional().map(RequestOrigin::correlationId).ifPresent(c -> context.put("requestId", c));
        if (ctx.requestId() != null) {
            context.putIfAbsent("requestId", ctx.requestId());
        }
        SlaTargets.Target target = sla.sla().get(t.severity());
        Instant now = clock.now();
        UUID id = Ids.newId();
        store.insert(ctx.tenantId(), id, store.nextTicketNo(), t.severity(), t.moduleCode(), cap(t.subject(), 200),
                cap(t.description(), 10_000), locale, json.writeValueAsString(context), ctx.userAccountId(),
                now, now.plus(target.firstResponse()), now.plus(target.resolution()));
        return view(false, ctx.tenantId(), id);
    }

    @SaasTransactional(readOnly = true)
    public List<TicketView> mine(boolean openOnly) {
        return store.list(false, openOnly, null, 200).stream().map(t -> withClock(t, List.of())).toList();
    }

    @SaasTransactional(readOnly = true)
    public TicketView get(UUID id) {
        return view(false, TenantContext.current().tenantId(), id);
    }

    /** The reporter's side adds to the ticket; a ticket waiting for the customer is back in progress. */
    @SaasTransactional
    public TicketView comment(UUID id, Comment c) {
        UUID tenant = TenantContext.current().tenantId();
        Ticket t = store.find(false, tenant, id, true).orElseThrow(() -> ApiException.notFound("support ticket", id));
        if ("CLOSED".equals(t.status())) {
            throw ApiException.conflict("ticket-closed", "The ticket is closed; open a new one");
        }
        if (c == null || blank(c.body())) {
            throw ApiException.unprocessable("comment-required", "body is required");
        }
        store.addEvent(false, tenant, id, "USER", TenantContext.current().userAccountId(), "COMMENT", null,
                cap(c.body(), 10_000));
        String next = "WAITING_CUSTOMER".equals(t.status()) || "RESOLVED".equals(t.status()) ? "IN_PROGRESS"
                : t.status();
        store.update(false, tenant, id, next, false, null);
        return view(false, tenant, id);
    }

    // ---------------------------------------------------------------- vendor desk

    @PlatformTransactional(readOnly = true)
    public List<TicketView> desk(boolean openOnly, UUID tenantId) {
        return store.list(true, openOnly, tenantId, 500).stream().map(t -> withClock(t, List.of())).toList();
    }

    @PlatformTransactional(readOnly = true)
    public TicketView deskGet(UUID tenantId, UUID id) {
        return view(true, tenantId, id);
    }

    /** An operator's answer and / or status change; the first one stops the first-response clock. */
    @PlatformTransactional
    public TicketView respond(UUID tenantId, UUID id, StatusChange req) {
        Ticket t = store.find(true, tenantId, id, true)
                .orElseThrow(() -> ApiException.notFound("support ticket", id));
        if (req == null || (blank(req.comment()) && req.status() == null)) {
            throw ApiException.unprocessable("nothing-to-do", "Give a comment, a status or both");
        }
        String status = req.status() == null ? ("OPEN".equals(t.status()) ? "IN_PROGRESS" : t.status())
                : req.status();
        if (!OPERATOR_STATUSES.contains(status)) {
            throw ApiException.unprocessable("invalid-status", "status is one of " + OPERATOR_STATUSES);
        }
        if ("CLOSED".equals(t.status())) {
            throw ApiException.conflict("ticket-closed", "The ticket is closed");
        }
        UUID op = PlatformContext.operatorId();
        if (!blank(req.comment())) {
            store.addEvent(true, tenantId, id, "OPERATOR", op, "COMMENT", null, cap(req.comment(), 10_000));
        }
        if (!status.equals(t.status())) {
            store.addEvent(true, tenantId, id, "OPERATOR", op, "STATUS", status, null);
        }
        store.update(true, tenantId, id, status, true, op);
        audit.append(tenantId, "support.TicketUpdated", Map.of("ticketNo", t.ticketNo(), "from", t.status(),
                "to", status, "commented", !blank(req.comment())));
        notifyTenant(tenantId, t, status);
        return view(true, tenantId, id);
    }

    private void notifyTenant(UUID tenantId, Ticket t, String status) {
        Runnable send = () -> notices.ifAvailable(n -> TenantContext.runWith(
                new TenantContext(tenantId, null, "support-desk", null, null),
                () -> n.notify(new TenantNotices.Notice(TenantNotices.SUPPORT_TICKET_UPDATED,
                        SaasPermissions.SUPPORT_TICKET_VIEW, Map.of("ticketNo", t.ticketNo(), "status", status),
                        "support_ticket", t.id(), "/support/tickets/" + t.id(), null))));
        if (TransactionSynchronizationManager.isSynchronizationActive()) {
            TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                @Override
                public void afterCommit() {
                    try {
                        send.run();
                    } catch (RuntimeException e) {
                        org.slf4j.LoggerFactory.getLogger(SupportTicketService.class)
                                .warn("Support ticket notice not sent: {}", e.toString());
                    }
                }
            });
        } else {
            send.run();
        }
    }

    // ---------------------------------------------------------------- helpers

    private TicketView view(boolean operator, UUID tenantId, UUID id) {
        Ticket t = store.find(operator, tenantId, id, false)
                .orElseThrow(() -> ApiException.notFound("support ticket", id));
        return withClock(t, store.events(operator, tenantId, id));
    }

    private TicketView withClock(Ticket t, List<Event> events) {
        Instant now = clock.now();
        boolean first = t.firstResponseAt() == null ? now.isAfter(t.firstResponseDueAt())
                : t.firstResponseAt().isAfter(t.firstResponseDueAt());
        Instant done = t.resolvedAt() != null ? t.resolvedAt() : t.closedAt();
        boolean resolution = done == null ? now.isAfter(t.resolutionDueAt()) : done.isAfter(t.resolutionDueAt());
        return new TicketView(t, first, resolution, events);
    }

    private static String cap(String s, int max) {
        String v = s.strip();
        return v.length() > max ? v.substring(0, max) : v;
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }
}
