package vn.yourhrm.payroll.internal.application.structure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Candidate;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Criteria;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.LineSpec;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.Resolution;
import vn.yourhrm.payroll.internal.domain.structure.StructureRules.StructureSpec;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.structure.StructureStore;
import vn.yourhrm.payroll.internal.infra.structure.StructureStore.LineRow;
import vn.yourhrm.payroll.internal.infra.structure.StructureStore.StructureRow;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeSnapshot;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Salary structures (BR-PAY-007, US-PAY-014): lines with default amounts or formula overrides, matched to employees
 * by legal entity, grade, employee category, worker category, contract type and pay group, resolved by priority (rules
 * in {@link StructureRules}). Lifecycle DRAFT → ACTIVE → INACTIVE; only ACTIVE structures resolve. Two ACTIVE
 * structures with the same priority that could apply to one employee on one day are refused (409
 * {@code structure-priority-conflict}, decision P6-01), on activation and on a change of an active structure. Lines can
 * change at any time: a payroll run freezes what it used in its config snapshot (decision P6-02, with the run stories).
 *
 * <p>Per-employee resolution reads the employee's attributes on the date from People ({@link EmployeeDirectory}, in
 * the caller's {@code hr.employee.view} scope) and the pay group from Payroll's own assignment.
 */
@Service
public class SalaryStructureService {

    public record CriteriaView(UUID legalEntityId, UUID gradeId, String employeeCategoryCode,
            String workerCategoryCode, String contractTypeCode, UUID payGroupId) {
    }

    public record LineView(UUID id, UUID componentId, String componentCode, String componentName,
            BigDecimal defaultAmount, UUID formulaId, int calcOrder, boolean mandatory) {
    }

    public record StructureView(UUID id, String code, String name, CriteriaView criteria, int priority,
            LocalDate validFrom, LocalDate validTo, String status, int version, List<LineView> lines) {
    }

    public record StructureInput(String code, String name, CriteriaView criteria, Integer priority,
            LocalDate validFrom, LocalDate validTo) {
    }

    public record LineInput(UUID componentId, BigDecimal defaultAmount, UUID formulaId, Integer calcOrder,
            Boolean mandatory) {
    }

    /** A resolution: the criteria used, the structure that applies (null when none) and every match in rank order. */
    public record ResolutionView(LocalDate asOf, UUID employmentId, CriteriaView criteria, StructureView structure,
            List<String> matchedCodes, boolean ambiguous) {
    }

    private final StructureStore store;
    private final ComponentStore components;
    private final EmployeeDirectory employees;
    private final PayDb db;
    private final BusinessClock clock;

    public SalaryStructureService(StructureStore store, ComponentStore components, EmployeeDirectory employees,
            PayDb db, BusinessClock clock) {
        this.store = store;
        this.components = components;
        this.employees = employees;
        this.db = db;
        this.clock = clock;
    }

    @PayTransactional(readOnly = true)
    public List<StructureView> list(String status) {
        return store.structures(status == null ? null : status.strip().toUpperCase(Locale.ROOT)).stream()
                .map(r -> view(r, false)).toList();
    }

    @PayTransactional(readOnly = true)
    public StructureView get(UUID id) {
        return view(load(id), true);
    }

    @PayTransactional
    public StructureView create(StructureInput in) {
        return get(store.insert(spec(in, null)));
    }

    /** The header (criteria, priority, dates, name); never the code. */
    @PayTransactional
    public StructureView update(UUID id, StructureInput in, Integer version) {
        StructureRow current = store.lock(id).orElseThrow(() -> ApiException.notFound("salary structure", id));
        checkVersion(current, version);
        if (in.code() != null && !in.code().strip().equalsIgnoreCase(current.spec().code())) {
            throw ApiException.unprocessable("structure-code-immutable", "The structure code never changes");
        }
        StructureSpec spec = spec(in, current.spec().code());
        if ("ACTIVE".equals(current.status())) {
            checkNoPriorityConflict(id, spec);
        }
        store.update(id, spec, current.status(), current.version());
        return get(id);
    }

    /** Replaces the lines: each an ACTIVE pay component, with a default amount or a usable formula override. */
    @PayTransactional
    public StructureView replaceLines(UUID id, List<LineInput> in, Integer version) {
        StructureRow current = store.lock(id).orElseThrow(() -> ApiException.notFound("salary structure", id));
        checkVersion(current, version);
        List<LineSpec> lines = StructureRules.lines(in == null ? List.of() : in.stream()
                .map(l -> new LineSpec(l.componentId(), l.defaultAmount(), l.formulaId(),
                        l.calcOrder() == null ? 0 : l.calcOrder(), l.mandatory() == null || l.mandatory()))
                .toList());
        for (LineSpec l : lines) {
            var c = components.component(l.componentId()).orElseThrow(() -> ApiException.unprocessable(
                    "unknown-component", "Pay component " + l.componentId() + " does not exist"));
            if (!"ACTIVE".equals(c.status())) {
                throw ApiException.unprocessable("component-inactive", "Pay component " + c.data().code()
                        + " is INACTIVE");
            }
            if (l.formulaId() != null && !components.formulaUsable(l.formulaId())) {
                throw ApiException.unprocessable("formula-not-found", "Formula " + l.formulaId()
                        + " does not exist or is not active");
            }
        }
        store.replaceLines(id, lines);
        store.update(id, current.spec(), current.status(), current.version());
        return get(id);
    }

    /** DRAFT / INACTIVE → ACTIVE (needs at least one line), ACTIVE → INACTIVE. */
    @PayTransactional
    public StructureView setStatus(UUID id, String status, Integer version) {
        StructureRow current = store.lock(id).orElseThrow(() -> ApiException.notFound("salary structure", id));
        checkVersion(current, version);
        String st = status == null ? null : status.strip().toUpperCase(Locale.ROOT);
        if (!"ACTIVE".equals(st) && !"INACTIVE".equals(st)) {
            throw ApiException.unprocessable("invalid-status", "The status is ACTIVE or INACTIVE");
        }
        if ("ACTIVE".equals(st) && store.lines(id).isEmpty()) {
            throw ApiException.conflict("structure-without-lines", "Add at least one line before activating");
        }
        if ("ACTIVE".equals(st)) {
            checkNoPriorityConflict(id, current.spec());
        }
        store.update(id, current.spec(), st, current.version());
        return get(id);
    }

    private void checkNoPriorityConflict(UUID id, StructureSpec spec) {
        store.lockActivations();
        List<Candidate> active = store.structures("ACTIVE").stream().map(r -> new Candidate(r.id(), r.spec()))
                .toList();
        StructureRules.priorityConflict(id, spec, active).ifPresent(c -> {
            throw ApiException.conflict("structure-priority-conflict", "Structure " + c.spec().code()
                    + " has the same priority " + spec.priority() + " and can apply to the same employees on the"
                    + " same days; change the priority, the criteria or the dates");
        });
    }

    /** The structure that applies to explicit criteria on {@code asOf}. */
    @PayTransactional(readOnly = true)
    public ResolutionView resolve(CriteriaView criteria, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        Criteria c = criteria(criteria);
        return resolution(c, d, null);
    }

    /**
     * The structure that applies to an employment on {@code asOf}: legal entity, worker / employee category, grade of
     * the primary assignment and contract type from People; pay group from Payroll's assignment.
     */
    @PayTransactional(readOnly = true)
    public ResolutionView resolveForEmployment(UUID employmentId, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        EmployeeSnapshot e = employees.snapshot(employmentId, d, clock.now())
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
        UUID payGroup = db.jdbc().sql("""
                        select pay_group_id from pay.pay_group_assignment
                         where tenant_id = current_setting('app.tenant_id')::uuid and employment_id = :e
                           and status = 'ACTIVE' and valid_during @> cast(:d as date)""")
                .param("e", employmentId).param("d", d).query(UUID.class).optional().orElse(null);
        Criteria c = new Criteria(e.employment().legalEntityId(),
                e.primaryAssignment() == null ? null : e.primaryAssignment().gradeId(),
                e.employment().employeeCategoryCode(), e.employment().workerCategoryCode(),
                e.contract() == null ? null : e.contract().contractTypeCode(), payGroup);
        return resolution(c, d, employmentId);
    }

    private ResolutionView resolution(Criteria c, LocalDate d, UUID employmentId) {
        List<Candidate> active = store.activeOn(d).stream().map(r -> new Candidate(r.id(), r.spec())).toList();
        Resolution r = StructureRules.resolve(active, c, d);
        return new ResolutionView(d, employmentId, view(c), r.winner() == null ? null : get(r.winner().id()),
                r.matches().stream().map(m -> m.spec().code()).toList(), r.ambiguous());
    }

    private static StructureSpec spec(StructureInput in, String fixedCode) {
        return StructureRules.structure(fixedCode != null ? fixedCode : in.code(), in.name(), criteria(in.criteria()),
                in.priority(), in.validFrom(), in.validTo());
    }

    private static Criteria criteria(CriteriaView v) {
        return v == null ? new Criteria(null, null, null, null, null, null)
                : new Criteria(v.legalEntityId(), v.gradeId(), v.employeeCategoryCode(), v.workerCategoryCode(),
                        v.contractTypeCode(), v.payGroupId());
    }

    private static CriteriaView view(Criteria c) {
        return new CriteriaView(c.legalEntityId(), c.gradeId(), c.employeeCategoryCode(), c.workerCategoryCode(),
                c.contractTypeCode(), c.payGroupId());
    }

    private StructureRow load(UUID id) {
        return store.structure(id).orElseThrow(() -> ApiException.notFound("salary structure", id));
    }

    private static void checkVersion(StructureRow r, Integer version) {
        if (version == null || version != r.version()) {
            throw ApiException.conflict("stale-version", "The salary structure was changed by someone else; reload"
                    + " it");
        }
    }

    private StructureView view(StructureRow r, boolean withLines) {
        StructureSpec s = r.spec();
        List<LineView> lines = withLines ? store.lines(r.id()).stream().map(SalaryStructureService::line).toList()
                : List.of();
        return new StructureView(r.id(), s.code(), s.name(), view(s.criteria()), s.priority(), s.validFrom(),
                s.validTo(), r.status(), r.version(), lines);
    }

    private static LineView line(LineRow l) {
        LineSpec s = l.spec();
        return new LineView(l.id(), s.componentId(), l.componentCode(), l.componentName(), s.defaultAmount(),
                s.formulaId(), s.calcOrder(), s.mandatory());
    }
}
