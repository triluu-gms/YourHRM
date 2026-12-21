package vn.yourhrm.recruitment.internal.requisition;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Optional;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.recruitment.internal.plan.ActualHeadcount;
import vn.yourhrm.recruitment.internal.plan.PlanStore;
import vn.yourhrm.recruitment.internal.plan.PlanStore.LineRow;
import vn.yourhrm.recruitment.internal.plan.PlanStore.PlanRow;
import vn.yourhrm.recruitment.internal.requisition.RequisitionStore.RequisitionRow;

/**
 * BR-REC-008: the plan check of a requisition. The line is the one of the APPROVED plan version of the legal entity
 * whose period covers the target start date (else today) for the same org unit and Core position. Availability =
 * planned HC − actual HC (People, today) − open vacancies of the line's other live requisitions (pending, approved,
 * on hold) − accepted-not-started (reserved). No line → UNPLANNED; vacancies ≤ availability → WITHIN_PLAN, else
 * OVER_PLAN.
 */
@Component
class PlanCoverage {

    record Check(String classification, UUID lineId, UUID planId, Integer plannedHc, Integer actualHc,
            Integer openOnLine, Integer acceptedOnLine, Integer available) {

        static Check unplanned() {
            return new Check("UNPLANNED", null, null, null, null, null, null, null);
        }
    }

    private final PlanStore plans;
    private final RequisitionStore requisitions;
    private final ActualHeadcount actuals;

    PlanCoverage(PlanStore plans, RequisitionStore requisitions, ActualHeadcount actuals) {
        this.plans = plans;
        this.requisitions = requisitions;
        this.actuals = actuals;
    }

    Check check(UUID legalEntityId, UUID orgUnitId, UUID positionId, int vacancies, LocalDate targetStart,
            UUID requisitionId, LocalDate today) {
        if (positionId == null) {
            return Check.unplanned();
        }
        LocalDate asOf = targetStart == null ? today : targetStart;
        Optional<LineRow> found = Optional.empty();
        PlanRow plan = null;
        for (PlanRow p : plans.approvedCovering(legalEntityId, asOf)) {
            found = plans.lines(p.id()).stream()
                    .filter(l -> l.orgUnitId().equals(orgUnitId) && Objects.equals(l.positionId(), positionId))
                    .findFirst();
            if (found.isPresent()) {
                plan = p;
                break;
            }
        }
        if (found.isEmpty()) {
            return Check.unplanned();
        }
        LineRow line = found.get();
        ActualHeadcount.Result r = actuals.count(legalEntityId, today);
        int actual = r.available() ? r.get(orgUnitId, positionId).hc()
                : line.actualHcAtStart() == null ? 0 : line.actualHcAtStart();
        int open = 0;
        int accepted = 0;
        for (RequisitionRow other : requisitions.liveOfLine(line.id(), requisitionId)) {
            open += "PENDING_APPROVAL".equals(other.status()) || "RETURNED".equals(other.status())
                    ? other.vacancies() : other.openVacancies();
            accepted += other.reservedCount();
        }
        int available = line.plannedHc() - actual - open - accepted;
        return new Check(vacancies <= available ? "WITHIN_PLAN" : "OVER_PLAN", line.id(), plan.id(),
                line.plannedHc(), actual, open, accepted, available);
    }
}
