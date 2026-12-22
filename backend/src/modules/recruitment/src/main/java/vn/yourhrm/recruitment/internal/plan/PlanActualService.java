package vn.yourhrm.recruitment.internal.plan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.OrgStructureLabels;
import vn.yourhrm.recruitment.api.RecruitmentPermissions;
import vn.yourhrm.recruitment.internal.infra.RecTransactional;
import vn.yourhrm.recruitment.internal.plan.PlanStore.LineDemand;
import vn.yourhrm.recruitment.internal.plan.PlanStore.LineRow;
import vn.yourhrm.recruitment.internal.plan.PlanStore.PlanRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Plan vs actual (BR-REC-005, report R-01): per line and rolled up per org unit and for the plan, Budget HC, Actual HC
 * (People, as of today or the period end when it is over), Open vacancies (approved / on-hold requisitions not filled
 * or reserved), Accepted-not-started (reserved vacancies: accepted offers before the start date, BR-REC-047), Pending
 * approval and Variance = Budget − Actual − Open − Accepted. Computed on read, so it is always current (stronger than
 * the "at least daily" refresh). Budget cost is shown with {@code rec.plan.cost_view}; actual cost is not available
 * (salary data belongs to People / Payroll).
 */
@Service
public class PlanActualService {

    public record Figures(int budgetHc, BigDecimal budgetFte, int actualHc, BigDecimal actualFte, int openVacancies,
            int acceptedNotStarted, int pendingApproval, int variance, BigDecimal budgetCostPeriod) {

        static Figures zero() {
            return new Figures(0, BigDecimal.ZERO, 0, BigDecimal.ZERO, 0, 0, 0, 0, null);
        }

        Figures plus(Figures o) {
            return new Figures(budgetHc + o.budgetHc, budgetFte.add(o.budgetFte), actualHc + o.actualHc,
                    actualFte.add(o.actualFte), openVacancies + o.openVacancies,
                    acceptedNotStarted + o.acceptedNotStarted, pendingApproval + o.pendingApproval,
                    variance + o.variance, budgetCostPeriod == null ? o.budgetCostPeriod
                            : o.budgetCostPeriod == null ? budgetCostPeriod : budgetCostPeriod.add(o.budgetCostPeriod));
        }
    }

    public record LineActual(UUID lineId, UUID orgUnitId, String orgUnitCode, String orgUnitName, UUID positionId,
            String proposedPositionRef, String remapStatus, Figures figures) {
    }

    public record OrgUnitActual(UUID orgUnitId, String orgUnitCode, String orgUnitName, Figures figures) {
    }

    public record PlanActual(UUID planId, String planCode, int planVersion, String status, LocalDate asOf,
            boolean actualsAvailable, boolean costVisible, Figures total, List<OrgUnitActual> orgUnits,
            List<LineActual> lines) {
    }

    private final PlanStore store;
    private final ActualHeadcount actuals;
    private final AuthorizationService authz;
    private final OrgStructureLabels labels;

    public PlanActualService(PlanStore store, ActualHeadcount actuals, AuthorizationService authz,
            OrgStructureLabels labels) {
        this.store = store;
        this.actuals = actuals;
        this.authz = authz;
        this.labels = labels;
    }

    @RecTransactional(readOnly = true)
    public PlanActual planActual(UUID planId) {
        return planActual(planId, RecruitmentPermissions.PLAN_VIEW);
    }

    /** R-01 for the APPROVED plan of the legal entity whose period covers {@code date}. */
    @RecTransactional(readOnly = true)
    public PlanActual approvedPlanActual(UUID legalEntityId, LocalDate date, String permission) {
        UUID id = store.approvedCovering(legalEntityId, date).stream().findFirst().map(PlanRow::id)
                .orElseThrow(() -> ApiException.notFound("Approved staffing plan", legalEntityId));
        return planActual(id, permission);
    }

    @RecTransactional(readOnly = true)
    public PlanActual planActual(UUID planId, String permission) {
        PlanRow p = store.plan(planId).orElseThrow(() -> ApiException.notFound("Staffing plan", planId));
        AuthorizationTarget le = new AuthorizationTarget.LegalEntity(p.legalEntityId());
        if (!authz.can(permission, le)) {
            throw ApiException.notFound("Staffing plan", planId);
        }
        boolean cost = authz.can(RecruitmentPermissions.PLAN_COST_VIEW, le);
        LocalDate today = PlanService.today();
        LocalDate asOf = today.isAfter(p.periodEnd()) ? p.periodEnd()
                : today.isBefore(p.periodStart()) ? p.periodStart() : today;
        ActualHeadcount.Result r = actuals.count(p.legalEntityId(), asOf);
        Map<UUID, LineDemand> demand = store.demand(planId);
        List<LineRow> lines = store.lines(planId);
        Map<UUID, OrgStructureLabels.Label> names = labels.orgUnits(
                lines.stream().map(LineRow::orgUnitId).distinct().toList(), asOf);

        List<LineActual> out = new ArrayList<>();
        Map<UUID, Figures> perUnit = new LinkedHashMap<>();
        Figures total = Figures.zero();
        for (LineRow l : lines) {
            ActualHeadcount.Count a = l.positionId() == null && PlanService.UNPOSITIONED_REF.equals(
                    l.proposedPositionRef()) ? r.get(l.orgUnitId(), null)
                    : l.positionId() == null ? ActualHeadcount.Count.ZERO : r.get(l.orgUnitId(), l.positionId());
            LineDemand d = demand.getOrDefault(l.id(), new LineDemand(l.id(), 0, 0, 0));
            Figures f = new Figures(l.plannedHc(), l.plannedFte(), a.hc(), a.fte(), d.openVacancies(),
                    d.acceptedNotStarted(), d.pendingVacancies(),
                    l.plannedHc() - a.hc() - d.openVacancies() - d.acceptedNotStarted(),
                    cost ? l.budgetCostPeriod() : null);
            OrgStructureLabels.Label label = names.get(l.orgUnitId());
            out.add(new LineActual(l.id(), l.orgUnitId(), label == null ? null : label.code(),
                    label == null ? null : label.name(), l.positionId(), l.proposedPositionRef(), l.remapStatus(), f));
            perUnit.merge(l.orgUnitId(), f, Figures::plus);
            total = total.plus(f);
        }
        List<OrgUnitActual> units = perUnit.entrySet().stream().map(e -> {
            OrgStructureLabels.Label label = names.get(e.getKey());
            return new OrgUnitActual(e.getKey(), label == null ? null : label.code(),
                    label == null ? null : label.name(), e.getValue());
        }).toList();
        return new PlanActual(p.id(), p.planCode(), p.planVersion(), p.status(), asOf, r.available(), cost, total,
                units, out);
    }
}
