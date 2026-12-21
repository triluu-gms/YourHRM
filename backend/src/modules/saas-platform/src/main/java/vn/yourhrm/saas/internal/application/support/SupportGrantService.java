package vn.yourhrm.saas.internal.application.support;

import java.time.Duration;
import java.time.Instant;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SupportGrantEnded;
import vn.yourhrm.saas.internal.application.SaasProcessTypes;
import vn.yourhrm.saas.internal.application.audit.PlatformAudit;
import vn.yourhrm.saas.internal.infra.PlatformDb;
import vn.yourhrm.saas.internal.infra.PlatformOutbox;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.SaasOutbox;
import vn.yourhrm.saas.internal.infra.SaasTransactional;
import vn.yourhrm.saas.internal.infra.entitlement.CommercialStore;
import vn.yourhrm.saas.internal.infra.support.ImpersonationStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.Counts;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.GrantRow;
import vn.yourhrm.saas.internal.infra.support.SupportGrantStore.NewAccess;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.shared.common.tenancy.SupportSession;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowEvents.HistoryEntry;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartResult;

/**
 * The life of a platform support grant (BR-SAAS-033, P6, US-SAAS-016/017):
 * <ol>
 *   <li>An operator (role SUPPORT_AGENT) requests it for one tenant: ticket, modules, READ / READ_WRITE, sensitive
 *       flag, duration of at most 72 h, reason. Written on the platform pool under the operator, audited in the
 *       platform chain and (row audit) in the tenant's audit store.</li>
 *   <li>The tenant decides through the Core workflow {@code saas.SUPPORT_GRANT} (default: the tenant owner), started
 *       for an external requester. Only an approval by a tenant user counts: a flow that would approve without any
 *       user acting rejects the grant (operators never get access by default). On approval the window starts:
 *       {@code [now, now + requested hours]}.</li>
 *   <li>Core accepts the operator token only while the grant is usable ({@link SaasSupportGrants}); the first request
 *       makes it ACTIVE and starts the session in the operator access log.</li>
 *   <li>It ends by expiry (job), revocation by the tenant, or the operator ending it; a still requested grant can
 *       be withdrawn. Each end writes SESSION_END with the session summary and publishes
 *       {@code saas.SupportGrantEnded}, which Core turns into a notification to the tenant.</li>
 * </ol>
 */
@Service
public class SupportGrantService {

    private static final Logger log = LoggerFactory.getLogger(SupportGrantService.class);

    static final String SUBJECT_TYPE = "saas.support_grant";
    /** Module codes of a grant: the permission prefixes Core grants in a support session. */
    static final Set<String> MODULES = Set.of("core", "ppl", "att", "pay", "rec", "saas");
    /** BR-SAAS-033: a grant lasts at most 72 hours (also a CHECK on saas.support_grant). */
    static final int MAX_HOURS = 72;
    /** A request nobody decided within this time is closed as WITHDRAWN by the expiry job. */
    static final Duration STALE_REQUEST = Duration.ofDays(7);

    /** What an operator asks for. */
    public record GrantRequest(UUID tenantId, String ticketRef, List<String> modules, String accessMode,
            Boolean includesSensitive, Integer hours, String reason, Boolean allowsImpersonation) {

        public GrantRequest(UUID tenantId, String ticketRef, List<String> modules, String accessMode,
                Boolean includesSensitive, Integer hours, String reason) {
            this(tenantId, ticketRef, modules, accessMode, includesSensitive, hours, reason, null);
        }
    }

    /** A grant as shown to the operator and to the tenant. */
    public record GrantView(UUID id, UUID tenantId, UUID operatorId, String operatorName, String ticketRef,
            Set<String> modules, String accessMode, boolean includesSensitive, String reason, int requestedHours,
            String status, UUID decidedBy, Instant decidedAt, String decisionNote, Instant validFrom,
            Instant validTo, UUID workflowInstanceId, Instant firstUsedAt, Instant endedAt, String endReason,
            Map<String, Object> sessionSummary, Instant createdAt, boolean allowsImpersonation) {
    }

    private final SupportGrantStore store;
    private final ImpersonationStore impersonations;
    private final CommercialStore tenants;
    private final WorkflowService workflow;
    private final PlatformAudit platformAudit;
    private final PlatformOutbox platformOutbox;
    private final SaasOutbox saasOutbox;
    private final BusinessClock clock;
    private final JsonMapper json;
    private final TransactionTemplate platformTx;
    private final TransactionTemplate saasTx;

    public SupportGrantService(SupportGrantStore store, ImpersonationStore impersonations, CommercialStore tenants, WorkflowService workflow,
            PlatformAudit platformAudit, PlatformOutbox platformOutbox, SaasOutbox saasOutbox, BusinessClock clock,
            JsonMapper json, @Qualifier(PlatformDb.TX) PlatformTransactionManager platformTxManager,
            @Qualifier(SaasDb.TX) PlatformTransactionManager saasTxManager) {
        this.store = store;
        this.impersonations = impersonations;
        this.tenants = tenants;
        this.workflow = workflow;
        this.platformAudit = platformAudit;
        this.platformOutbox = platformOutbox;
        this.saasOutbox = saasOutbox;
        this.clock = clock;
        this.json = json;
        this.platformTx = new TransactionTemplate(platformTxManager);
        this.saasTx = new TransactionTemplate(saasTxManager);
    }

    // =========================================================================================== operator side

    /** Step 1: an operator's request; returns the grant, REQUESTED (or REJECTED when no approval could start). */
    public GrantView request(GrantRequest r, String operatorName) {
        UUID operator = requireOperator();
        Valid v = validate(r);
        CommercialStore.Tenant tenant = platformTx.execute(s -> tenants.tenant(r.tenantId()))
                .orElseThrow(() -> ApiException.notFound("tenant", r.tenantId()));
        if (!Set.of("TRIAL", "ACTIVE", "SUSPENDED").contains(tenant.state())) {
            throw ApiException.conflict("tenant-not-live", "Support access needs a live tenant (it is "
                    + tenant.state() + ")");
        }
        String name = operatorName == null || operatorName.isBlank() ? operator.toString() : operatorName.strip();
        Instant now = clock.now();
        UUID id = platformTx.execute(s -> {
            UUID g = store.insertRequest(r.tenantId(), operator, name, v.ticketRef(), v.modules(), v.readWrite(),
                    v.sensitive(), v.reason(), v.hours(), now);
            boolean impersonation = Boolean.TRUE.equals(r.allowsImpersonation());
            if (impersonation) {
                store.allowImpersonation(r.tenantId(), g);
            }
            Map<String, Object> d = new LinkedHashMap<>();
            d.put("support_grant_id", g.toString());
            d.put("ticket_ref", v.ticketRef());
            d.put("modules", String.join(",", v.modules()));
            d.put("access_mode", v.readWrite() ? "READ_WRITE" : "READ");
            d.put("includes_sensitive", v.sensitive());
            d.put("hours", v.hours());
            d.put("allows_impersonation", impersonation);
            platformAudit.record("support.GrantRequested", r.tenantId(), d);
            return g;
        });
        Map<String, Object> summary = new LinkedHashMap<>();
        if (Boolean.TRUE.equals(r.allowsImpersonation())) {
            // D-dev3-06/08: first, so the inbox shows it prominently; Core's inbox renders it as a warning
            summary.put("impersonation", "INCLUDED");
        }
        summary.put("operatorName", name);
        summary.put("ticketRef", v.ticketRef());
        summary.put("modules", String.join(", ", v.modules()));
        summary.put("accessMode", v.readWrite() ? "READ_WRITE" : "READ");
        summary.put("includesSensitive", v.sensitive());
        summary.put("hours", v.hours());
        summary.put("reason", v.reason());
        // BR-SAAS-035: the approver sees that "view as user" is asked; approving the grant is the tenant's consent
        summary.put("allowsImpersonation", Boolean.TRUE.equals(r.allowsImpersonation()));
        try {
            StartResult started = inTenant(r.tenantId(), () -> workflow.startForExternalRequester(
                    new StartRequest(SaasProcessTypes.SUPPORT_GRANT, SUBJECT_TYPE, id, null, "support-grant:" + id,
                            null, null, null, null, null, null, summary, Map.of(), Map.of()),
                    name + " (platform support)"));
            platformTx.executeWithoutResult(s -> store.setWorkflow(r.tenantId(), id, started.instanceId()));
        } catch (RuntimeException ex) {
            log.warn("Approval of support grant {} for tenant {} could not start: {}", id, r.tenantId(),
                    ex.getMessage());
            platformTx.executeWithoutResult(s -> store.failRequest(r.tenantId(), id,
                    "The approval could not be started: " + ex.getMessage()));
            throw ex instanceof ApiException api ? api
                    : ApiException.unprocessable("approval-not-started", "The tenant approval could not be started");
        }
        return view(platformTx.execute(s -> store.findAsPlatform(r.tenantId(), id, false)).orElseThrow());
    }

    /** The operator's own grants (any tenant), newest first. */
    public List<GrantView> mine(UUID tenantId, String status) {
        UUID operator = requireOperator();
        return platformTx.execute(s -> store.listAsPlatform(operator, tenantId, status, 200)).stream()
                .map(this::view).toList();
    }

    public GrantView mineOne(UUID tenantId, UUID grantId) {
        UUID operator = requireOperator();
        GrantRow g = platformTx.execute(s -> store.findAsPlatform(tenantId, grantId, false))
                .filter(x -> x.operatorId().equals(operator))
                .orElseThrow(() -> ApiException.notFound("support grant", grantId));
        return view(g);
    }

    /**
     * The operator withdraws a request (its approval is cancelled) or ends an approved / active grant early. Written
     * on the platform pool, so the tenant audit names the operator.
     */
    public GrantView endByOperator(UUID tenantId, UUID grantId) {
        UUID operator = requireOperator();
        GrantRow g = platformTx.execute(s -> store.findAsPlatform(tenantId, grantId, false))
                .filter(x -> x.operatorId().equals(operator))
                .orElseThrow(() -> ApiException.notFound("support grant", grantId));
        boolean requested = SupportGrantStore.REQUESTED.equals(g.status());
        if (!requested && !isOpen(g)) {
            throw ApiException.conflict("grant-closed", "The support grant is already " + g.status());
        }
        String reason = requested ? "WITHDRAWN" : "ENDED_BY_OPERATOR";
        boolean ended = Boolean.TRUE.equals(platformTx.execute(s -> {
            GrantRow locked = store.findAsPlatform(tenantId, grantId, true).orElseThrow();
            return close(true, locked, SupportGrantStore.REVOKED, reason, operator);
        }));
        if (ended && requested && g.workflowInstanceId() != null) {
            try {
                inTenant(tenantId, () -> {
                    workflow.cancelByOwner(g.workflowInstanceId(), "Withdrawn by the platform operator");
                    return null;
                });
            } catch (RuntimeException ex) {
                log.warn("Cancelling the approval of withdrawn support grant {} failed: {}", grantId, ex.getMessage());
            }
        }
        return view(platformTx.execute(s -> store.findAsPlatform(tenantId, grantId, false)).orElseThrow());
    }

    // ============================================================================================= tenant side

    @SaasTransactional(readOnly = true)
    public List<GrantView> ofTenant(String status) {
        refuseSupportSession();
        return store.listOfTenant(TenantContext.current().tenantId(), status).stream().map(this::view).toList();
    }

    @SaasTransactional(readOnly = true)
    public GrantView ofTenant(UUID grantId) {
        refuseSupportSession();
        return store.find(TenantContext.current().tenantId(), grantId, false).map(this::view)
                .orElseThrow(() -> ApiException.notFound("support grant", grantId));
    }

    /** A tenant admin revokes an approved or active grant before it expires (US-SAAS-016). */
    @SaasTransactional
    public GrantView revoke(UUID grantId) {
        refuseSupportSession();
        TenantContext ctx = TenantContext.current();
        GrantRow g = store.find(ctx.tenantId(), grantId, true)
                .orElseThrow(() -> ApiException.notFound("support grant", grantId));
        if (!isOpen(g)) {
            throw ApiException.conflict("grant-not-open", "Only an approved or active support grant can be revoked"
                    + " (it is " + g.status() + ")");
        }
        close(false, g, SupportGrantStore.REVOKED, "REVOKED_BY_TENANT", ctx.userAccountId());
        return view(store.find(ctx.tenantId(), grantId, false).orElseThrow());
    }

    /**
     * The outcome of {@code saas.SUPPORT_GRANT}, in the approver's tenant context: APPROVED by a tenant user opens the
     * window, REJECTED rejects; WITHDRAWN / CANCELLED close a request that is still open.
     */
    @SaasTransactional
    public Map<String, Object> applyOutcome(UUID grantId, String outcome, List<HistoryEntry> history) {
        UUID tenant = TenantContext.current().tenantId();
        GrantRow g = store.find(tenant, grantId, true)
                .orElseThrow(() -> ApiException.notFound("support grant", grantId));
        if (!SupportGrantStore.REQUESTED.equals(g.status())) {
            return Map.of("supportGrantId", grantId.toString(), "status", g.status(), "applied", false);
        }
        Optional<HistoryEntry> decision = history.stream()
                .filter(h -> h.actorUserId() != null && ("APPROVE".equals(h.action()) || "REJECT".equals(h.action())))
                .reduce((a, b) -> b);
        switch (outcome) {
            case "APPROVED" -> {
                if (decision.isEmpty()) {
                    // never by default: an approval nobody of the tenant gave does not open access (BR-SAAS-033)
                    store.reject(tenant, grantId, null, "Approved without a tenant approver; refused");
                } else {
                    Instant from = clock.now();
                    store.approve(tenant, grantId, decision.get().actorUserId(), decision.get().comment(), from,
                            from.plusSeconds(Math.max(1, Math.min(g.requestedHours(), MAX_HOURS)) * 3600L));
                }
            }
            case "REJECTED" -> store.reject(tenant, grantId, decision.map(HistoryEntry::actorUserId).orElse(null),
                    decision.map(HistoryEntry::comment).orElse(null));
            default -> close(false, g, SupportGrantStore.REVOKED, "WITHDRAWN", null);
        }
        GrantRow after = store.find(tenant, grantId, false).orElseThrow();
        return Map.of("supportGrantId", grantId.toString(), "status", after.status(), "applied", true);
    }

    // ================================================================================================== expiry

    /**
     * Ends every grant whose window has passed (EXPIRED) and closes requests nobody decided within
     * {@link #STALE_REQUEST} (WITHDRAWN), each in its tenant's context (SaaS pool, actor SYSTEM). Returns the number
     * ended. Idempotent.
     */
    public int expireDue() {
        Instant now = clock.now();
        List<GrantRow> due = PlatformContext.isBound()
                ? platformTx.execute(s -> store.dueForExpiry(now, now.minus(STALE_REQUEST), 500))
                : call(() -> PlatformContext.call("SUPPORT_EXPIRY",
                        () -> platformTx.execute(s -> store.dueForExpiry(now, now.minus(STALE_REQUEST), 500))));
        int ended = 0;
        for (GrantRow g : due) {
            try {
                Boolean done = inTenant(g.tenantId(), () -> saasTx.execute(s -> {
                    GrantRow locked = store.find(g.tenantId(), g.id(), true).orElseThrow();
                    boolean request = SupportGrantStore.REQUESTED.equals(locked.status());
                    return close(false, locked, request ? SupportGrantStore.REVOKED : SupportGrantStore.EXPIRED,
                            request ? "WITHDRAWN" : "EXPIRED", null);
                }));
                if (Boolean.TRUE.equals(done)) {
                    ended++;
                    if (SupportGrantStore.REQUESTED.equals(g.status()) && g.workflowInstanceId() != null) {
                        inTenant(g.tenantId(), () -> {
                            workflow.cancelByOwner(g.workflowInstanceId(), "Support request not decided in time");
                            return null;
                        });
                    }
                }
            } catch (RuntimeException ex) {
                log.error("Ending support grant {} of tenant {} failed; retried on the next run", g.id(),
                        g.tenantId(), ex);
            }
        }
        return ended;
    }

    // =================================================================================================== shared

    /**
     * Closes {@code g} (locked by the caller) with the session summary, SESSION_END in the access log (when it was
     * ever usable) and {@code saas.SupportGrantEnded}. {@code asPlatform}: the caller's transaction is on the
     * platform pool. Returns false when it was already closed.
     */
    private boolean close(boolean asPlatform, GrantRow g, String status, String endReason, UUID endedBy) {
        Counts c = store.counts(asPlatform, g.tenantId(), g.id());
        Map<String, Object> summary = new LinkedHashMap<>();
        summary.put("requests", c.requests());
        summary.put("views", c.views());
        summary.put("changes", c.changes());
        summary.put("exports", c.exports());
        summary.put("firstAccessAt", c.firstAt() == null ? null : c.firstAt().toString());
        summary.put("lastAccessAt", c.lastAt() == null ? null : c.lastAt().toString());
        summary.put("endReason", endReason);
        if (g.allowsImpersonation()) {
            // D-dev3-06: the tenant sees whom the operator viewed as
            summary.put("impersonatedUsers", impersonations.impersonatedUsers(asPlatform, g.tenantId(), g.id())
                    .stream().map(UUID::toString).toList());
        }
        String summaryJson = json.writeValueAsString(summary);
        if (!store.end(asPlatform, g.tenantId(), g.id(), status, endReason, endedBy, summaryJson)) {
            return false;
        }
        impersonations.endOpen(asPlatform, g.tenantId(), g.id(), "GRANT_CLOSED");
        if (g.approvedBy() != null) {
            store.insertAccess(asPlatform, new NewAccess(g.tenantId(), g.operatorId(), display(g),
                    "SUPPORT_SESSION", g.id(), g.id(), g.ticketRef(), reasonOf(g), "SESSION_END", g.modules(),
                    "support_grant", null, summaryJson, null, null));
        }
        SupportGrantEnded event = new SupportGrantEnded(g.tenantId(), g.id(), g.ticketRef(), display(g), endReason,
                c.requests(), c.changes(), c.exports(), clock.today());
        if (asPlatform) {
            platformOutbox.publish(event);
            platformAudit.record("support.GrantEnded", g.tenantId(), Map.of("support_grant_id", g.id().toString(),
                    "end_reason", endReason, "requests", c.requests()));
        } else {
            saasOutbox.publish(event);
        }
        return true;
    }

    static boolean isOpen(GrantRow g) {
        return SupportGrantStore.APPROVED.equals(g.status()) || SupportGrantStore.ACTIVE.equals(g.status());
    }

    static String display(GrantRow g) {
        return g.operatorDisplay() == null ? g.operatorId().toString() : g.operatorDisplay();
    }

    static String reasonOf(GrantRow g) {
        return g.reason() == null || g.reason().isBlank() ? "Support ticket " + g.ticketRef() : g.reason();
    }

    @SuppressWarnings("unchecked")
    GrantView view(GrantRow g) {
        Map<String, Object> summary = g.sessionSummary() == null ? null : json.readValue(g.sessionSummary(), Map.class);
        return new GrantView(g.id(), g.tenantId(), g.operatorId(), display(g), g.ticketRef(), g.modules(),
                g.accessMode(), g.includesSensitive(), g.reason(), g.requestedHours(), g.status(), g.decidedBy(),
                g.decidedAt(), g.decisionNote(), g.validFrom(), g.validTo(), g.workflowInstanceId(), g.firstUsedAt(),
                g.endedAt(), g.endReason(), summary, g.createdAt(), g.allowsImpersonation());
    }

    /** Grant oversight is the tenant's own: never inside a support session (defence in depth to privileged perms). */
    static void refuseSupportSession() {
        if (SupportSession.optional().isPresent()) {
            throw new ApiException(HttpStatus.FORBIDDEN, "support-session-not-allowed",
                    "Support grants are managed by the tenant, not in a support session");
        }
    }

    private record Valid(String ticketRef, Set<String> modules, boolean readWrite, boolean sensitive, int hours,
            String reason) {
    }

    static Valid validate(GrantRequest r) {
        if (r == null || r.tenantId() == null) {
            throw ApiException.unprocessable("tenant-required", "Name the tenant");
        }
        if (r.ticketRef() == null || r.ticketRef().isBlank()) {
            throw ApiException.unprocessable("ticket-required", "A support grant needs a ticket reference");
        }
        if (r.reason() == null || r.reason().isBlank()) {
            throw ApiException.unprocessable("reason-required", "Explain why access is needed");
        }
        if (r.modules() == null || r.modules().isEmpty()) {
            throw ApiException.unprocessable("modules-required", "Name at least one module");
        }
        Set<String> modules = new LinkedHashSet<>();
        for (String m : r.modules()) {
            String code = m == null ? "" : m.strip().toLowerCase();
            if (!MODULES.contains(code)) {
                throw ApiException.unprocessable("unknown-module", "Unknown module " + m + "; one of " + MODULES);
            }
            modules.add(code);
        }
        String mode = r.accessMode() == null ? "READ" : r.accessMode().strip().toUpperCase();
        if (!"READ".equals(mode) && !"READ_WRITE".equals(mode)) {
            throw ApiException.unprocessable("invalid-access-mode", "accessMode is READ or READ_WRITE");
        }
        int hours = r.hours() == null ? 0 : r.hours();
        if (hours < 1 || hours > MAX_HOURS) {
            throw ApiException.unprocessable("invalid-duration", "A support grant lasts 1 to " + MAX_HOURS + " hours");
        }
        return new Valid(r.ticketRef().strip(), modules, "READ_WRITE".equals(mode),
                Boolean.TRUE.equals(r.includesSensitive()), hours, r.reason().strip());
    }

    private static UUID requireOperator() {
        UUID op = PlatformContext.operatorId();
        if (op == null) {
            throw new IllegalStateException("A signed-in platform operator is required");
        }
        return op;
    }

    /** Runs Core work (workflow) in the tenant's context, without a user: system work on behalf of the platform. */
    static <T> T inTenant(UUID tenantId, Callable<T> op) {
        return call(() -> TenantContext.callWith(new TenantContext(tenantId, null, null, null, null), op));
    }

    private static <T> T call(Callable<T> op) {
        try {
            return op.call();
        } catch (RuntimeException e) {
            throw e;
        } catch (Exception e) {
            throw new IllegalStateException(e);
        }
    }
}
