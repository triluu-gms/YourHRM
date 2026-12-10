package vn.yourhrm.people.internal.application.salary;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.people.internal.application.DecisionService;
import vn.yourhrm.people.internal.application.assignment.EmploymentFacts.Employment;
import vn.yourhrm.people.internal.application.assignment.RetroFlags;
import vn.yourhrm.people.internal.application.assignment.RetroFlags.Retro;
import vn.yourhrm.people.internal.application.integration.HireApprovalGate;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.people.internal.infra.HrOutbox;
import vn.yourhrm.people.internal.infra.assignment.ProcessedMarkers;
import vn.yourhrm.people.internal.infra.salary.SalaryRow;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Writes {@code people.SalaryChanged} of a salary-record version to People's outbox (shared by the salary change
 * flows and the probation-pay sync). Runs in the caller's People transaction.
 */
@Component
public class SalaryPublisher {

    private final HrDb db;
    private final HrOutbox outbox;
    private final DecisionService decisions;
    private final RetroFlags retro;
    private final ProcessedMarkers markers;
    private final HireApprovalGate hireGate;
    private final BusinessClock clock;

    SalaryPublisher(HrDb db, HrOutbox outbox, DecisionService decisions, RetroFlags retro, ProcessedMarkers markers,
            HireApprovalGate hireGate, BusinessClock clock) {
        this.db = db;
        this.outbox = outbox;
        this.decisions = decisions;
        this.retro = retro;
        this.markers = markers;
        this.hireGate = hireGate;
        this.clock = clock;
    }

    /** Publishes the event of {@code row} now ({@code kind} HIRE / CHANGE / CORRECTION). */
    public void publish(Employment emp, SalaryRow row, String kind, UUID supersededId, boolean initialLoad) {
        Retro r = initialLoad ? Retro.NO : retro.of(emp.legalEntityId(), row.validFrom());
        String decisionNo = row.decisionId() == null ? null
                : decisions.find(row.decisionId()).map(DecisionService.Decision::decisionNo).orElse(null);
        String appendixNo = row.contractAppendixId() == null ? null : db.jdbc()
                .sql("select appendix_no from hr.contract_appendix where tenant_id = :t and id = :id")
                .param("t", TenantContext.current().tenantId()).param("id", row.contractAppendixId())
                .query(String.class).optional().orElse(null);
        TenantContext ctx = TenantContext.current();
        outbox.publish(new SalaryChanged(ctx.tenantId(), emp.legalEntityId(), emp.personId(), emp.id(),
                row.validFrom(), kind, row.id(), supersededId, row.payBasis(), row.salaryKind(),
                row.baseSalaryAmount(), row.agreedNetAmount(), row.netGuaranteedScope(), row.siSalaryAmount(),
                row.currencyCode(), row.payScaleCode(), row.payScaleStepCode(), row.probationPct(), row.allowances(),
                row.actionCode(), row.reasonCode(), row.validFrom(), row.validTo(), row.decisionId(), decisionNo,
                row.contractAppendixId(), appendixNo, r.retro(), r.earliestAffectedPeriod(), initialLoad));
    }

    /**
     * Publishes the event of a version written outside the user flows when it is in force and the hire is approved,
     * and marks it so the daily job / the hire release does not publish it again. A future version is left to the
     * daily job ({@link SalaryService#publishDueChanges}), a held hire to {@link SalaryService#releaseHeldInitialEvents}.
     */
    public void publishIfDue(Employment emp, SalaryRow row, String kind, UUID supersededId) {
        if (row.validFrom().isAfter(clock.today()) || hireGate.pending(emp.id())) {
            return;
        }
        markers.lock(SalaryService.DUE_MARKER, row.id());
        if (markers.exists(SalaryService.DUE_MARKER, row.id())) {
            return;
        }
        publish(emp, row, kind, supersededId, false);
        markers.mark(SalaryService.DUE_MARKER, row.id(), "people.SalaryChanged", "PROCESSED");
    }
}
