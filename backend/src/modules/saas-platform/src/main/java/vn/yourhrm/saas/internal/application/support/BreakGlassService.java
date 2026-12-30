package vn.yourhrm.saas.internal.application.support;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.BreakGlassAccessEnded;
import vn.yourhrm.saas.api.BreakGlassAccessOpened;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.support.BreakGlassStore;
import vn.yourhrm.saas.internal.infra.support.BreakGlassStore.AccessRow;
import vn.yourhrm.saas.internal.infra.support.BreakGlassStore.RequestRow;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.NewAccess;
import vn.yourhrm.shared.auth.api.PlatformOperator;
import vn.yourhrm.shared.auth.api.spi.SupportGrants.Grant;
import vn.yourhrm.shared.common.audit.TenantAuditTrail;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Automated two-person break-glass (BR-SAAS-036; P1 only recorded it, {@link OperatorAccessLogService#recordBreakGlass}):
 * <ol>
 *   <li>an operator (PLATFORM_OPS) requests emergency access to named tenants for an incident: reason, READ or
 *       READ_WRITE, masked unless {@code includesSensitive}, 1..{@value #MAX_HOURS} hours;</li>
 *   <li>a SECOND vendor person (PLATFORM_OPS or SECURITY_OFFICER, never the requester: service + DB CHECK) approves;
 *       the window starts then. Per tenant: an access row, SESSION_START in the operator access log, an event in the
 *       tenant's audit store, and {@code saas.BreakGlassAccessOpened} (tenant notification, due within
 *       {@code yhrm.saas.break-glass.notify-within}, default 24 h, sent at once);</li>
 *   <li>the operator's token (claim {@code support_grant_id} = request id) is accepted by Core only in a named tenant
 *       and only inside the window ({@link #grantFor}); each request is logged with access type BREAK_GLASS;</li>
 *   <li>it ends by expiry (job), or by either person; each tenant gets SESSION_END with the session counts.</li>
 * </ol>
 * Every step is in the platform audit chain.
 */
@Service
public class BreakGlassService {

    private static final Logger log = LoggerFactory.getLogger(BreakGlassService.class);

    /** BR-SAAS-036: at most 4 hours (also a CHECK). Vendor policy, not a legal value. */
    public static final int MAX_HOURS = 4;
    /** D-dev3-04: post-review by a SECURITY_OFFICER within 24 h of approval (same mark as the tenant notice). */
    static final Duration REVIEW_WITHIN = Duration.ofHours(24);
    static final Set<String> ALL_MODULES = SupportGrantService.MODULES;

    public record BreakGlassRequest(List<UUID> tenantIds, String incidentRef, String reason, String accessMode,
            Boolean includesSensitive, Integer hours) {
    }

    public record RequestView(UUID id, String incidentRef, String reason, List<UUID> tenantIds, String accessMode,
            boolean includesSensitive, int requestedHours, UUID requestedBy, String requestedByName, String status,
            UUID decidedBy, String decidedByName, Instant decidedAt, String decisionNote, Instant validFrom,
            Instant validTo, Instant endedAt, String endReason, Instant createdAt, List<AccessRow> tenants,
            boolean securityReviewRequired, Instant securityReviewDueAt, Instant reviewedAt, UUID reviewedBy,
            String reviewedByName, String reviewNote, boolean reviewOverdue) {
    }

    private final BreakGlassStore store;
    private final SupportGrantStore accessLog;
    private final CommercialStore tenants;
    private final PlatformAudit audit;
    private final PlatformOutbox outbox;
    private final ObjectProvider<TenantAuditTrail> tenantAudit;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final Duration notifyWithin;
    private final TransactionTemplate platformTx;
    private final OperatorAlerts alerts;
    private static final String CONSOLE_LINK = "/platform/support/break-glass/requests";

    public BreakGlassService(BreakGlassStore store, SupportGrantStore accessLog, CommercialStore tenants,
            PlatformAudit audit, PlatformOutbox outbox, ObjectProvider<TenantAuditTrail> tenantAudit,
            BusinessClock clock, JsonMapper json,
            @Value("${yhrm.saas.break-glass.notify-within:24h}") Duration notifyWithin,
            @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTxManager, OperatorAlerts alerts) {
        this.alerts = alerts;
        this.store = store;
        this.accessLog = accessLog;
        this.tenants = tenants;
        this.audit = audit;
        this.outbox = outbox;
        this.tenantAudit = tenantAudit;
        this.clock = clock;
        this.json = json;
        this.notifyWithin = notifyWithin.compareTo(Duration.ofHours(24)) > 0 ? Duration.ofHours(24) : notifyWithin;
        this.platformTx = new TransactionTemplate(platformTxManager);
    }

    // ================================================================================================ operator

    public RequestView request(BreakGlassRequest r, String operatorName) {
        UUID op = requireOperator();
        if (r == null || r.tenantIds() == null || r.tenantIds().isEmpty()) {
            throw ApiException.unprocessable("tenants-required", "Name the affected tenants");
        }
        if (blank(r.incidentRef()) || blank(r.reason())) {
            throw ApiException.unprocessable("incident-required", "Break-glass needs an incident reference and a reason");
        }
        String mode = r.accessMode() == null ? "READ" : r.accessMode().strip().toUpperCase();
        if (!Set.of("READ", "READ_WRITE").contains(mode)) {
            throw ApiException.unprocessable("invalid-access-mode", "accessMode is READ or READ_WRITE");
        }
        int hours = r.hours() == null ? MAX_HOURS : r.hours();
        if (hours < 1 || hours > MAX_HOURS) {
            throw ApiException.unprocessable("invalid-duration", "A break-glass access lasts 1 to " + MAX_HOURS + " hours");
        }
        List<UUID> ids = List.copyOf(new LinkedHashSet<>(r.tenantIds()));
        UUID id = platformTx.execute(s -> {
            for (UUID t : ids) {
                tenants.tenant(t).orElseThrow(() -> ApiException.notFound("tenant", t));
            }
            UUID req = store.insertRequest(r.incidentRef().strip(), r.reason().strip(), ids, mode,
                    Boolean.TRUE.equals(r.includesSensitive()), hours, op, name(operatorName, op),
                    isSecurityOfficer());
            audit.record("support.BreakGlassRequested", null, Map.of("break_glass_id", req.toString(),
                    "incident_ref", r.incidentRef().strip(), "tenants", ids.stream().map(UUID::toString).toList(),
                    "access_mode", mode, "includes_sensitive", Boolean.TRUE.equals(r.includesSensitive()),
                    "hours", hours));
            return req;
        });
        return view(id);
    }

    public List<RequestView> list(String status) {
        return platformTx.execute(s -> store.requests(status, 200)).stream().map(this::view).toList();
    }

    public RequestView one(UUID id) {
        return view(id);
    }

    /** The second person approves: the window opens now; every named tenant gets its row, log, audit and notice. */
    public RequestView approve(UUID id, String note, String approverName) {
        UUID op = requireOperator();
        platformTx.executeWithoutResult(s -> {
            RequestRow r = store.request(id, true).orElseThrow(() -> ApiException.notFound("break-glass request", id));
            requireRequested(r);
            if (r.requestedBy().equals(op)) {
                throw ApiException.unprocessable("second-approver-required",
                        "Break-glass needs a second vendor person; the requester cannot approve");
            }
            Instant from = clock.now();
            Instant to = from.plus(Duration.ofHours(r.requestedHours()));
            String approver = name(approverName, op);
            // D-dev3-04: two ops without a SECURITY_OFFICER -> a SECURITY_OFFICER reviews it afterwards (24 h)
            boolean officerTookPart = r.requesterSecurityOfficer() || isSecurityOfficer();
            Instant reviewDue = officerTookPart ? null : from.plus(REVIEW_WITHIN);
            store.approve(id, op, approver, trim(note), from, to, reviewDue);
            RequestRow approved = store.request(id, false).orElseThrow();
            if (reviewDue != null) {
                log.warn("SECURITY ALERT: break-glass {} (incident {}) approved without a SECURITY_OFFICER; "
                        + "post-review due by {}", id, approved.incidentRef(), reviewDue);
                audit.record("support.BreakGlassSecurityReviewRequired", null, Map.of("break_glass_id", id.toString(),
                        "incident_ref", approved.incidentRef(), "review_due_at", reviewDue.toString()));
                alerts.raise(new OperatorAlerts.Alert(OperatorAlerts.Type.BREAK_GLASS_REVIEW_REQUIRED, id,
                        approved.incidentRef(), approved.tenantIds(), reviewDue, CONSOLE_LINK));
            }
            for (UUID tenant : approved.tenantIds()) {
                store.insertAccess(tenant, approved, from, to, from.plus(notifyWithin));
                UUID auditId = appendTenantAudit(tenant, approved.requestedBy(), "BREAK_GLASS_OPENED", approved,
                        Map.of("approvedBy", approver, "validTo", to.toString()));
                accessLog.insertAccessAsPlatform(new NewAccess(tenant, approved.requestedBy(),
                        approved.requestedByDisplay(), "BREAK_GLASS", null, id, approved.incidentRef(),
                        approved.reason(), "SESSION_START", ALL_MODULES, "break_glass_request", auditId,
                        json.writeValueAsString(Map.of("approvedBy", approver, "accessMode", approved.accessMode(),
                                "masked", !approved.includesSensitive(), "validTo", to.toString())),
                        null, from));
                outbox.publish(new BreakGlassAccessOpened(tenant, id, approved.incidentRef(), approved.reason(),
                        approved.requestedByDisplay(), approver, approved.accessMode(), approved.includesSensitive(),
                        from, to, clock.today()));
                store.markNotified(tenant, id);
            }
            audit.record("support.BreakGlassApproved", null, Map.of("break_glass_id", id.toString(),
                    "requested_by", approved.requestedBy().toString(), "valid_from", from.toString(),
                    "valid_to", to.toString(), "tenants", approved.tenantIds().size()));
        });
        return view(id);
    }

    public RequestView reject(UUID id, String note, String approverName) {
        UUID op = requireOperator();
        platformTx.executeWithoutResult(s -> {
            RequestRow r = store.request(id, true).orElseThrow(() -> ApiException.notFound("break-glass request", id));
            requireRequested(r);
            if (r.requestedBy().equals(op)) {
                throw ApiException.unprocessable("second-approver-required",
                        "The requester withdraws (cancel), a second person rejects");
            }
            store.decideClosed(id, "REJECTED", op, name(approverName, op), trim(note));
            audit.record("support.BreakGlassRejected", null, Map.of("break_glass_id", id.toString()));
        });
        return view(id);
    }

    /** The requester cancels a request nobody decided yet. */
    public RequestView cancel(UUID id) {
        UUID op = requireOperator();
        platformTx.executeWithoutResult(s -> {
            RequestRow r = store.request(id, true).orElseThrow(() -> ApiException.notFound("break-glass request", id));
            requireRequested(r);
            if (!r.requestedBy().equals(op)) {
                throw new ApiException(HttpStatus.FORBIDDEN, "not-requester", "Only the requester cancels a break-glass request");
            }
            store.decideClosed(id, "CANCELLED", op, null, null);
            audit.record("support.BreakGlassCancelled", null, Map.of("break_glass_id", id.toString()));
        });
        return view(id);
    }

    /** The requester or the approver ends an open access early. */
    public RequestView end(UUID id) {
        UUID op = requireOperator();
        RequestRow r = platformTx.execute(s -> store.request(id, false))
                .orElseThrow(() -> ApiException.notFound("break-glass request", id));
        if (!op.equals(r.requestedBy()) && !op.equals(r.decidedBy())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "not-a-party",
                    "Only the requester or the approver ends a break-glass access");
        }
        if (!"APPROVED".equals(r.status())) {
            throw ApiException.conflict("break-glass-not-open", "The break-glass access is " + r.status());
        }
        close(id, "ENDED", op.equals(r.requestedBy()) ? "ENDED_BY_OPERATOR" : "ENDED_BY_APPROVER", op);
        return view(id);
    }

    /** Ends every access whose window passed (EXPIRED). Idempotent; called by the support expiry job. */
    public int expireDue() {
        Instant now = clock.now();
        List<RequestRow> due = call(() -> PlatformContext.isBound()
                ? platformTx.execute(s -> store.dueForExpiry(now, 200))
                : PlatformContext.call("BREAK_GLASS_EXPIRY", () -> platformTx.execute(s -> store.dueForExpiry(now, 200))));
        int n = 0;
        for (RequestRow r : due) {
            try {
                if (PlatformContext.isBound() ? close(r.id(), "EXPIRED", "EXPIRED", null)
                        : Boolean.TRUE.equals(call(() -> PlatformContext.call("BREAK_GLASS_EXPIRY",
                                () -> close(r.id(), "EXPIRED", "EXPIRED", null))))) {
                    n++;
                }
            } catch (RuntimeException ex) {
                log.error("Ending break-glass {} failed; retried on the next run", r.id(), ex);
            }
        }
        return n;
    }

    /**
     * D-dev3-04: a SECURITY_OFFICER who neither asked for nor approved the access confirms the post-review (note
     * required). 409 {@code review-not-required} when no review is due or it is done; 422 when a party reviews.
     */
    public RequestView review(UUID id, String note, String reviewerName) {
        UUID op = requireOperator();
        if (!isSecurityOfficer()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "security-officer-required",
                    "Only a SECURITY_OFFICER reviews a break-glass access");
        }
        if (blank(note)) {
            throw ApiException.unprocessable("review-note-required", "Say what was checked in the review");
        }
        platformTx.executeWithoutResult(s -> {
            RequestRow r = store.request(id, true).orElseThrow(() -> ApiException.notFound("break-glass request", id));
            if (!r.securityReviewRequired() || r.reviewedAt() != null) {
                throw ApiException.conflict("review-not-required", "No post-review is due for this break-glass access");
            }
            if (op.equals(r.requestedBy()) || op.equals(r.decidedBy())) {
                throw ApiException.unprocessable("independent-reviewer-required",
                        "The requester or the approver cannot review their own break-glass access");
            }
            store.review(id, op, name(reviewerName, op), note.strip());
            audit.record("support.BreakGlassReviewed", null, Map.of("break_glass_id", id.toString(),
                    "late", r.securityReviewDueAt() != null && clock.now().isAfter(r.securityReviewDueAt())));
        });
        return view(id);
    }

    /**
     * Raises, once each, the alerts of D-dev3-04 (post-review overdue) and D-dev3-05 (tenant notice not recorded by
     * its 24 h deadline): error log + platform audit. Called by the support expiry job. Returns the alerts raised.
     */
    public int alertOverdue() {
        Instant now = clock.now();
        return PlatformContext.isBound() ? overdue(now)
                : call(() -> PlatformContext.call("BREAK_GLASS_MONITOR", () -> overdue(now)));
    }

    private int overdue(Instant now) {
        return platformTx.execute(s -> {
            int n = 0;
            for (RequestRow r : store.claimOverdueReviews(now, 100)) {
                log.error("SECURITY ALERT: break-glass {} (incident {}) not reviewed by a SECURITY_OFFICER since {}",
                        r.id(), r.incidentRef(), r.securityReviewDueAt());
                audit.record("support.BreakGlassReviewOverdue", null, Map.of("break_glass_id", r.id().toString(),
                        "review_due_at", String.valueOf(r.securityReviewDueAt())));
                alerts.raise(new OperatorAlerts.Alert(OperatorAlerts.Type.BREAK_GLASS_REVIEW_OVERDUE, r.id(),
                        r.incidentRef(), r.tenantIds(), r.securityReviewDueAt(), CONSOLE_LINK));
                n++;
            }
            for (AccessRow a : store.claimOverdueNotices(now, 100)) {
                log.error("OPERATOR ALERT: break-glass {} notice to tenant {} not recorded by {}", a.requestId(),
                        a.tenantId(), a.notifyDueAt());
                audit.record("support.BreakGlassNoticeOverdue", a.tenantId(), Map.of("break_glass_id",
                        a.requestId().toString(), "notify_due_at", String.valueOf(a.notifyDueAt())));
                alerts.raise(new OperatorAlerts.Alert(OperatorAlerts.Type.BREAK_GLASS_NOTICE_OVERDUE, a.requestId(),
                        null, java.util.List.of(a.tenantId()), a.notifyDueAt(), CONSOLE_LINK));
                n++;
            }
            return n;
        });
    }

    // ============================================================================== Core's grant check (tenant)

    /**
     * The break-glass access {@code requestId} as a support grant for Core's check, read in the token's tenant
     * (RLS): status ACTIVE while open (the window is checked by {@link Grant#usableAt}), EXPIRED once ended. Empty when
     * the request does not name this tenant.
     */
    Grant grantFor(UUID tenantId, UUID requestId) {
        return store.access(tenantId, requestId).map(a -> new Grant(a.requestId(), a.tenantId(), a.operatorId(),
                a.incidentRef(), ALL_MODULES, "READ_WRITE".equals(a.accessMode()), a.includesSensitive(),
                "OPEN".equals(a.status()) ? "ACTIVE" : "EXPIRED", a.approvedBy(), a.validFrom(), a.validTo()))
                .orElse(null);
    }

    /** Access-log row of one accepted break-glass request (tenant pool), SESSION first-use marker included. */
    void recordAccess(Grant g, String action, String method, String path, UUID auditEventId, String clientIp) {
        AccessRow a = store.access(g.tenantId(), g.id()).orElseThrow();
        store.markUsed(g.tenantId(), g.id());
        Map<String, Object> detail = new LinkedHashMap<>();
        detail.put("method", method);
        detail.put("path", path);
        detail.put("masked", !a.includesSensitive());
        accessLog.insertAccess(false, new NewAccess(a.tenantId(), a.operatorId(), a.operatorDisplay(), "BREAK_GLASS",
                null, a.requestId(), a.incidentRef(), a.reason(), action, ALL_MODULES, "http_request", auditEventId,
                json.writeValueAsString(detail), clientIp, null));
    }

    // ================================================================================================ helpers

    private boolean close(UUID id, String status, String endReason, UUID by) {
        Boolean done = platformTx.execute(s -> {
            RequestRow r = store.request(id, true).orElseThrow();
            if (!store.end(id, status, endReason, by)) {
                return false;
            }
            for (AccessRow a : store.accessesOf(id)) {
                long[] c = store.counts(a.tenantId(), id);
                Map<String, Object> summary = new LinkedHashMap<>();
                summary.put("requests", c[0]);
                summary.put("changes", c[1]);
                summary.put("exports", c[2]);
                summary.put("endReason", endReason);
                String summaryJson = json.writeValueAsString(summary);
                store.endAccess(a.tenantId(), id, endReason, summaryJson);
                UUID auditId = appendTenantAudit(a.tenantId(), r.requestedBy(), "BREAK_GLASS_ENDED", r,
                        Map.of("endReason", endReason, "requests", String.valueOf(c[0])));
                accessLog.insertAccessAsPlatform(new NewAccess(a.tenantId(), r.requestedBy(), r.requestedByDisplay(),
                        "BREAK_GLASS", null, id, r.incidentRef(), r.reason(), "SESSION_END", ALL_MODULES,
                        "break_glass_request", auditId, summaryJson, null, null));
                // D-dev3-05: the tenant gets the session summary when the access ends
                outbox.publish(new BreakGlassAccessEnded(a.tenantId(), id, r.incidentRef(), r.requestedByDisplay(),
                        endReason, c[0], c[1], c[2], a.validFrom(), clock.now(), clock.today()));
            }
            audit.record("support.BreakGlassEnded", null, Map.of("break_glass_id", id.toString(),
                    "end_reason", endReason));
            return true;
        });
        return Boolean.TRUE.equals(done);
    }

    private UUID appendTenantAudit(UUID tenant, UUID operator, String action, RequestRow r, Map<String, String> extra) {
        TenantAuditTrail trail = tenantAudit.getIfAvailable();
        if (trail == null) {
            return null;
        }
        Map<String, String> d = new LinkedHashMap<>();
        d.put("incidentRef", r.incidentRef());
        d.put("reason", r.reason());
        d.put("accessMode", r.accessMode());
        d.putAll(extra);
        return trail.append(tenant, operator, null, action, "break_glass_request", r.id(), d);
    }

    private RequestView view(UUID id) {
        return platformTx.execute(s -> store.request(id, false).map(this::view)
                .orElseThrow(() -> ApiException.notFound("break-glass request", id)));
    }

    private RequestView view(RequestRow r) {
        List<AccessRow> rows = new ArrayList<>(store.accessesOf(r.id()));
        return new RequestView(r.id(), r.incidentRef(), r.reason(), r.tenantIds(), r.accessMode(),
                r.includesSensitive(), r.requestedHours(), r.requestedBy(), r.requestedByDisplay(), r.status(),
                r.decidedBy(), r.decidedByDisplay(), r.decidedAt(), r.decisionNote(), r.validFrom(), r.validTo(),
                r.endedAt(), r.endReason(), r.createdAt(), rows, r.securityReviewRequired(), r.securityReviewDueAt(),
                r.reviewedAt(), r.reviewedBy(), r.reviewedByDisplay(), r.reviewNote(),
                r.securityReviewRequired() && r.reviewedAt() == null && r.securityReviewDueAt() != null
                        && clock.now().isAfter(r.securityReviewDueAt()));
    }

    private static void requireRequested(RequestRow r) {
        if (!"REQUESTED".equals(r.status())) {
            throw ApiException.conflict("break-glass-decided", "The break-glass request is already " + r.status());
        }
    }

    private static boolean isSecurityOfficer() {
        return PlatformOperator.optional().map(o -> o.hasAnyRole(PlatformOperator.SECURITY_OFFICER)).orElse(false);
    }

    private static UUID requireOperator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("A signed-in platform operator is required");
        }
        return op;
    }

    private static String name(String n, UUID op) {
        return n == null || n.isBlank() ? op.toString() : n.strip();
    }

    private static boolean blank(String s) {
        return s == null || s.isBlank();
    }

    private static String trim(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static <T> T call(java.util.concurrent.Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
