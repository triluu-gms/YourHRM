package vn.yourhrm.attendance.internal.application.escalation;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.signoff.SignoffCatalogues;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.escalation.EscalationStore;
import vn.yourhrm.attendance.internal.infra.escalation.EscalationStore.Candidate;
import vn.yourhrm.attendance.internal.infra.escalation.EscalationStore.Logged;
import vn.yourhrm.attendance.internal.infra.escalation.EscalationStore.OpenPeriod;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;

/**
 * Automatic escalation of requests still pending before the attendance period closes (BR-ATT-084). Delegation and
 * the approver's absence stay with Core's workflow; T&amp;A only decides <em>when</em>: for each OPEN / IN_REVIEW
 * period whose close deadline (Payroll's, else the period end) is at most
 * {@value SignoffCatalogues#SETTING_ESCALATE_DAYS_BEFORE_CLOSE} days away (0 = off, per legal entity), every leave,
 * overtime, correction, trip and WFH request on days of the period, pending for at least
 * {@value SignoffCatalogues#SETTING_ESCALATE_MIN_PENDING_DAYS} days, is escalated through
 * {@link WorkflowService#escalateByOwner} (Core P2 SLA escalation: next manager above the assignee, else an HR Admin)
 * once per period, and logged in {@code att.escalation_log}. Run by the nightly job (step ESCALATION) and by hand.
 */
@Service
public class PendingEscalationService {

    private static final Logger log = LoggerFactory.getLogger(PendingEscalationService.class);

    public record PeriodRun(UUID periodId, UUID legalEntityId, LocalDate deadline, int candidates, int escalated,
            int tasksMoved, List<String> failures) {
    }

    private final EscalationStore store;
    private final WorkflowService workflow;
    private final Settings settings;
    private final AuthorizationService authz;
    private final BusinessClock clock;

    public PendingEscalationService(EscalationStore store, WorkflowService workflow, Settings settings,
            AuthorizationService authz, BusinessClock clock) {
        this.store = store;
        this.workflow = workflow;
        this.settings = settings;
        this.authz = authz;
        this.clock = clock;
    }

    /** The manual run ({@code att.escalation.run}): one legal entity in scope, or tenant-wide. */
    @AttTransactional
    public List<PeriodRun> runInScope(UUID legalEntityId) {
        boolean allowed = legalEntityId == null
                ? authz.hasTenantWidePermission(AttendancePermissions.ESCALATION_RUN)
                : authz.can(AttendancePermissions.ESCALATION_RUN, new AuthorizationTarget.LegalEntity(legalEntityId));
        if (!allowed) {
            throw new ApiException(HttpStatus.FORBIDDEN, "legal-entity-not-in-scope",
                    "Running the escalation needs att.escalation.run for the legal entity (or the tenant)");
        }
        return run(legalEntityId, "MANUAL");
    }

    /** The run of the bound tenant (nightly job: no user), optionally one legal entity. */
    @AttTransactional
    public List<PeriodRun> run(UUID legalEntityId, String triggeredBy) {
        LocalDate today = clock.today();
        Instant now = clock.now();
        List<PeriodRun> out = new ArrayList<>();
        for (OpenPeriod p : store.openPeriods(legalEntityId)) {
            LocalDate deadline = p.closeDeadline() != null ? p.closeDeadline() : p.periodEnd();
            Settings.Scope scope = new Settings.Scope(p.legalEntityId(), null);
            long daysBefore = settings.longValue(SignoffCatalogues.SETTING_ESCALATE_DAYS_BEFORE_CLOSE, scope,
                    p.periodEnd());
            if (daysBefore <= 0 || today.isBefore(deadline.minusDays(daysBefore))) {
                continue;
            }
            long minPending = Math.max(0, settings.longValue(SignoffCatalogues.SETTING_ESCALATE_MIN_PENDING_DAYS,
                    scope, p.periodEnd()));
            List<Candidate> candidates = store.candidates(p.id(), p.legalEntityId(), p.periodStart(), p.periodEnd(),
                    now.minus(Duration.ofDays(minPending)));
            int escalated = 0;
            int moved = 0;
            List<String> failures = new ArrayList<>();
            for (Candidate c : candidates) {
                try {
                    int n = workflow.escalateByOwner(c.workflowInstanceId(), "Pending before the attendance period "
                            + p.periodStart() + " - " + p.periodEnd() + " closes (deadline " + deadline + ")");
                    if (store.log(p.id(), p.legalEntityId(), c, n, triggeredBy)) {
                        escalated++;
                        moved += n;
                    }
                } catch (RuntimeException e) {
                    log.warn("Escalation of {} {} (workflow {}) failed: {}", c.kind(), c.id(), c.workflowInstanceId(),
                            e.getMessage());
                    failures.add(c.kind() + " " + c.id() + ": " + e.getMessage());
                }
            }
            out.add(new PeriodRun(p.id(), p.legalEntityId(), deadline, candidates.size(), escalated, moved, failures));
        }
        return out;
    }

    @AttTransactional(readOnly = true)
    public List<Logged> ofPeriod(UUID periodId, UUID legalEntityId) {
        return store.ofPeriod(periodId);
    }
}
