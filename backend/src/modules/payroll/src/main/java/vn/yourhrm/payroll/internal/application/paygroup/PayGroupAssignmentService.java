package vn.yourhrm.payroll.internal.application.paygroup;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayGroupAssigned;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Cancel;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Change;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Insert;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Replace;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Reshape;
import vn.yourhrm.payroll.internal.domain.paygroup.AssignmentPlanner.Span;
import vn.yourhrm.payroll.internal.domain.paygroup.PayGroupRule;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAssignmentStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAssignmentStore.AssignmentRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAssignmentStore.Employment;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupAssignmentStore.RuleRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.GroupRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Employment → pay group assignment (BR-PAY-085, US-PAY-021, IF-PAY-P-19). Payroll is the single owner (R2-02 §5
 * #25); People has no pay-group field. Pattern A: one ACTIVE pay group per employment on any date.
 *
 * <ul>
 * <li><b>Rules</b> per legal entity: worker category, employee category (P8-01) and workplace location, NULL = any;
 * the lowest priority in force that matches wins. Ambiguous rules (same priority, overlapping validity, criteria
 * that can match one employment) are rejected (P6-01).</li>
 * <li><b>By rule</b> on {@code people.EmployeeHired} (from the hire date, previews included, for the onboarding
 * readiness), {@code people.AssignmentChanged} of the PRIMARY assignment and {@code people.EmploymentChanged} (from
 * the version's start). A rule never replaces a MANUAL or OPENING_LOAD row, and when no rule matches the current
 * assignment is kept (P13-01). A change that would reach into a period of a frozen run (SUBMITTED or later) starts
 * the day after that period instead.</li>
 * <li><b>Manual override</b> with a reason over any date range (409 {@code assignment-period-frozen} when a frozen run
 * covers it); cancelling an override hands the range back to the rules.</li>
 * <li>Termination ends the rows on the termination date + 1 (P8-03); a cancelled hire cancels them (P8-02).</li>
 * <li>Every row a change touches emits {@code pay.PayGroupAssigned} (status ACTIVE / CANCELLED).</li>
 * <li>Active employments without a pay group on a date are the BR-PAY-085 exception list.</li>
 * </ul>
 * Data scope: the employment's legal entity (view {@code pay.paygroup.view}, change {@code pay.paygroup.assign},
 * rules {@code pay.paygroup.update}); outside it the employment does not exist (404).
 */
@Service
public class PayGroupAssignmentService {

    public static final String RULE = "RULE";
    public static final String MANUAL = "MANUAL";

    public record RuleView(UUID id, UUID payGroupId, String payGroupCode, UUID legalEntityId,
            String workerCategoryCode, String employeeCategoryCode, UUID locationId, int priority,
            LocalDate validFrom, LocalDate validTo, String status, int version) {
    }

    public record RuleInput(UUID payGroupId, String workerCategoryCode, String employeeCategoryCode, UUID locationId,
            Integer priority, LocalDate validFrom, LocalDate validTo, String status) {
    }

    public record AssignmentView(UUID id, UUID employmentId, UUID payGroupId, String payGroupCode,
            UUID legalEntityId, LocalDate validFrom, LocalDate validTo, String source, UUID ruleId,
            String reasonCode, String status, int version) {
    }

    /** What an evaluation did. */
    public enum Outcome {
        ASSIGNED, UNCHANGED, KEPT_OVERRIDE, NO_MATCHING_RULE
    }

    public record Evaluation(UUID employmentId, Outcome outcome, LocalDate from, List<AssignmentView> changed) {
    }

    public record UnassignedView(UUID employmentId, UUID legalEntityId, String employeeNo, String fullName,
            String status, LocalDate hireDate) {
    }

    public record BatchResult(LocalDate asOf, List<Evaluation> assigned, List<UnassignedView> unmatched) {
    }

    private final PayGroupAssignmentStore store;
    private final PayGroupStore groups;
    private final PayOutbox outbox;
    private final AuthorizationService authz;

    private final PayAccess access;

    public PayGroupAssignmentService(PayGroupAssignmentStore store, PayGroupStore groups, PayOutbox outbox,
            AuthorizationService authz, PayAccess access) {
        this.access = access;
        this.store = store;
        this.groups = groups;
        this.outbox = outbox;
        this.authz = authz;
    }

    // ============================================================================================ rules

    @PayTransactional(readOnly = true)
    public List<RuleView> rules(UUID legalEntityId, UUID payGroupId) {
        Map<UUID, Boolean> visible = new HashMap<>();
        Map<UUID, String> codes = new HashMap<>();
        return store.rules(legalEntityId, payGroupId).stream()
                .filter(r -> visible.computeIfAbsent(r.rule().legalEntityId(),
                        le -> authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(le))))
                .map(r -> view(r, codes)).toList();
    }

    @PayTransactional
    public RuleView createRule(RuleInput in) {
        GroupRow g = group(in.payGroupId());
        requireScope(PayrollPermissions.PAYGROUP_UPDATE, g.spec().legalEntityId());
        PayGroupRule rule = rule(null, g, in);
        checkAmbiguity(rule);
        UUID id = store.insertRule(rule);
        return view(store.rule(id).orElseThrow(), new HashMap<>());
    }

    /** Replaces the criteria, priority, validity and status; the pay group never changes. */
    @PayTransactional
    public RuleView updateRule(UUID id, RuleInput in, Integer version) {
        RuleRow current = store.rule(id).orElseThrow(() -> ApiException.notFound("pay group rule", id));
        if (!authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(current.rule()
                .legalEntityId()))) {
            throw ApiException.notFound("pay group rule", id);
        }
        requireScope(PayrollPermissions.PAYGROUP_UPDATE, current.rule().legalEntityId());
        if (version == null) {
            throw ApiException.unprocessable("version-required", "The version you edited is required");
        }
        if (in.payGroupId() != null && !in.payGroupId().equals(current.rule().payGroupId())) {
            throw ApiException.unprocessable("pay-group-rule-group-immutable", "The pay group of a rule never"
                    + " changes; create a new rule");
        }
        GroupRow g = group(current.rule().payGroupId());
        PayGroupRule rule = rule(id, g, in);
        checkAmbiguity(rule);
        if (!store.updateRule(id, rule, version)) {
            throw ApiException.conflict("stale-version", "The rule was changed by someone else; reload it");
        }
        return view(store.rule(id).orElseThrow(), new HashMap<>());
    }

    private static PayGroupRule rule(UUID id, GroupRow g, RuleInput in) {
        return new PayGroupRule(id, g.id(), g.spec().legalEntityId(), in.workerCategoryCode(),
                in.employeeCategoryCode(), in.locationId(), in.priority() == null ? 100 : in.priority(),
                in.validFrom(), in.validTo(), in.status());
    }

    private void checkAmbiguity(PayGroupRule rule) {
        for (RuleRow other : store.rules(rule.legalEntityId(), null)) {
            if (rule.ambiguousWith(other.rule())) {
                throw ApiException.conflict("pay-group-rule-ambiguous", "Rule " + other.rule().id() + " has the"
                        + " same priority " + rule.priority() + ", overlaps in time and can match the same"
                        + " employment; give one of them another priority or narrower criteria");
            }
        }
    }

    private RuleView view(RuleRow r, Map<UUID, String> codes) {
        PayGroupRule x = r.rule();
        String code = codes.computeIfAbsent(x.payGroupId(), g -> groups.group(g).map(gr -> gr.spec().code())
                .orElse(null));
        return new RuleView(x.id(), x.payGroupId(), code, x.legalEntityId(), x.workerCategoryCode(),
                x.employeeCategoryCode(), x.locationId(), x.priority(), x.validFrom(), x.validTo(), x.status(),
                r.version());
    }

    // ============================================================================================ queries

    @PayTransactional(readOnly = true)
    public List<AssignmentView> assignments(UUID employmentId, boolean withCancelled) {
        visibleEmployment(employmentId, PayrollPermissions.PAYGROUP_VIEW);
        return store.assignments(employmentId, withCancelled).stream().map(PayGroupAssignmentService::view)
                .toList();
    }

    /** BR-PAY-085 exception: employments employed on {@code asOf} without a pay group (legal entities in scope). */
    @PayTransactional(readOnly = true)
    public List<UnassignedView> unassigned(UUID legalEntityId, LocalDate asOf) {
        LocalDate d = asOf == null ? today() : asOf;
        Map<UUID, Boolean> visible = new HashMap<>();
        return store.unassigned(legalEntityId, d).stream()
                .filter(e -> visible.computeIfAbsent(e.legalEntityId(), le -> authz.can(
                        PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(le))))
                .map(PayGroupAssignmentService::unassignedView).toList();
    }

    // ============================================================================================ manual

    /** A manual override [{@code from}, {@code to}) with a reason (US-PAY-021). */
    @PayTransactional
    public List<AssignmentView> assign(UUID employmentId, UUID payGroupId, LocalDate from, LocalDate to,
            String reasonCode) {
        Employment e = visibleEmployment(employmentId, PayrollPermissions.PAYGROUP_VIEW);
        requireScope(PayrollPermissions.PAYGROUP_ASSIGN, e.legalEntityId());
        requireConfidentialAccess(employmentId);
        String reason = reasonCode == null || reasonCode.isBlank() ? null
                : reasonCode.strip().toUpperCase(Locale.ROOT);
        if (reason == null) {
            throw ApiException.unprocessable("reason-required", "A manual pay-group assignment needs a reason");
        }
        if (from == null) {
            throw ApiException.unprocessable("valid-from-required", "The date the assignment applies from is"
                    + " required");
        }
        if (to != null && !to.isAfter(from)) {
            throw ApiException.unprocessable("invalid-period", "The assignment must end after it starts");
        }
        if (from.isBefore(e.hireDate())) {
            throw ApiException.unprocessable("assignment-before-hire", "The assignment starts before the hire date "
                    + e.hireDate());
        }
        GroupRow g = group(payGroupId);
        if (!access.groupVisible(g.id())) {
            throw ApiException.notFound("pay group", payGroupId);
        }
        if (!g.spec().legalEntityId().equals(e.legalEntityId())) {
            throw ApiException.unprocessable("pay-group-other-legal-entity", "The pay group belongs to another legal"
                    + " entity than the employment");
        }
        if (!"ACTIVE".equals(g.status())) {
            throw ApiException.unprocessable("pay-group-inactive", "The pay group is inactive");
        }
        List<AssignmentRow> rows = store.lockActive(employmentId);
        Set<UUID> touched = new LinkedHashSet<>();
        touched.add(payGroupId);
        rows.stream().filter(r -> r.span().covers(from) || overlaps(r, from, to)).forEach(r -> touched.add(
                r.payGroupId()));
        if (store.frozenRunOverlaps(List.copyOf(touched), from, to)) {
            throw ApiException.conflict("assignment-period-frozen", "A submitted or approved payroll run covers part"
                    + " of this range; change the assignment from a later date");
        }
        Span placed = new Span(null, payGroupId, from, to, MANUAL, null, reason);
        return apply(e, AssignmentPlanner.place(spans(rows), placed));
    }

    /** Cancels a MANUAL override and hands its range back to the rules. */
    @PayTransactional
    public List<AssignmentView> cancelOverride(UUID assignmentId) {
        AssignmentRow row = store.assignment(assignmentId)
                .orElseThrow(() -> ApiException.notFound("pay group assignment", assignmentId));
        Employment e = visibleEmployment(row.employmentId(), PayrollPermissions.PAYGROUP_VIEW);
        requireScope(PayrollPermissions.PAYGROUP_ASSIGN, e.legalEntityId());
        requireConfidentialAccess(row.employmentId());
        if (!MANUAL.equals(row.source()) || !"ACTIVE".equals(row.status())) {
            throw ApiException.conflict("assignment-not-an-active-override", "Only an ACTIVE manual override can be"
                    + " cancelled");
        }
        store.lockActive(row.employmentId());
        if (store.frozenRunOverlaps(List.of(row.payGroupId()), row.validFrom(), row.validTo())) {
            throw ApiException.conflict("assignment-period-frozen", "A submitted or approved payroll run covers part"
                    + " of this override");
        }
        // the row goes back to the rule matching on its start (reused, so consumers without status follow), or is
        // cancelled when no rule matches; the override stays in the row audit
        Optional<PayGroupRule> rule = PayGroupRule.resolve(store.usableRules(e.legalEntityId()), facts(e),
                row.validFrom());
        if (rule.isEmpty()) {
            return apply(e, List.of(new Cancel(row.span())));
        }
        return apply(e, List.of(new Replace(row.span(), new Span(row.id(), rule.get().payGroupId(), row.validFrom(),
                row.validTo(), RULE, rule.get().id(), null))));
    }

    /**
     * Assigns by rule every employment of the legal entity that is employed on {@code asOf} without a pay group,
     * from the start of its gap (the hire date or the end of its previous row).
     */
    @PayTransactional
    public BatchResult applyRules(UUID legalEntityId, LocalDate asOf) {
        if (legalEntityId == null) {
            throw ApiException.unprocessable("legal-entity-required", "The legal entity is required");
        }
        requireScope(PayrollPermissions.PAYGROUP_ASSIGN, legalEntityId);
        LocalDate d = asOf == null ? today() : asOf;
        List<Evaluation> assigned = new ArrayList<>();
        List<UnassignedView> unmatched = new ArrayList<>();
        for (Employment e : store.unassigned(legalEntityId, d)) {
            LocalDate from = e.hireDate();
            for (AssignmentRow r : store.lockActive(e.employmentId())) {
                if (r.validTo() != null && !r.validTo().isAfter(d) && r.validTo().isAfter(from)) {
                    from = r.validTo();
                }
            }
            Evaluation ev = evaluate(e, from, facts(e));
            if (ev.outcome() == Outcome.ASSIGNED) {
                assigned.add(ev);
            } else {
                unmatched.add(unassignedView(e));
            }
        }
        return new BatchResult(d, assigned, unmatched);
    }

    // ============================================================================================ events (system)

    /**
     * People told Payroll the employment's facts from {@code from} (hire, primary assignment or employment
     * classification change): stores the placement and assigns by rule. No authorisation (a consumer).
     */
    @PayTransactional
    public Evaluation onPlacement(UUID employmentId, UUID legalEntityId, LocalDate hireDate, LocalDate from,
            String workerCategoryCode, String employeeCategoryCode, UUID locationId) {
        store.setPlacement(employmentId, employeeCategoryCode, locationId);
        Employment known = store.employment(employmentId).orElse(null);
        Employment e = new Employment(employmentId, known == null ? null : known.personId(), legalEntityId,
                known == null ? null : known.employeeNo(), known == null ? null : known.fullName(),
                known == null ? "ACTIVE" : known.status(), hireDate != null ? hireDate
                        : known == null ? from : known.hireDate(), known == null ? null : known.endDate(),
                workerCategoryCode != null ? workerCategoryCode : known == null ? null : known.workerCategoryCode(),
                employeeCategoryCode != null ? employeeCategoryCode
                        : known == null ? null : known.employeeCategoryCode(),
                locationId != null ? locationId : known == null ? null : known.locationId());
        if (e.endDate() != null && from.isAfter(e.endDate())) {
            return new Evaluation(employmentId, Outcome.UNCHANGED, from, List.of());
        }
        return evaluate(e, from, facts(e));
    }

    /** Termination: the rows end on the day after the termination date (P8-03). */
    @PayTransactional
    public List<AssignmentView> onTerminated(UUID employmentId, UUID legalEntityId, LocalDate terminationDate) {
        List<AssignmentRow> rows = store.lockActive(employmentId);
        if (rows.isEmpty() || terminationDate == null) {
            return List.of();
        }
        return apply(employment(employmentId, legalEntityId), AssignmentPlanner.endAt(spans(rows),
                terminationDate.plusDays(1)));
    }

    /** A cancelled hire: every row is cancelled (P8-02). */
    @PayTransactional
    public List<AssignmentView> onHireCancelled(UUID employmentId, UUID legalEntityId) {
        List<AssignmentRow> rows = store.lockActive(employmentId);
        return apply(employment(employmentId, legalEntityId), rows.stream()
                .map(r -> (Change) new Cancel(r.span())).toList());
    }

    /** A cancelled termination with the employment reinstated: the last row is open-ended again. */
    @PayTransactional
    public List<AssignmentView> onTerminationCancelled(UUID employmentId, UUID legalEntityId) {
        List<AssignmentRow> rows = store.lockActive(employmentId);
        if (rows.isEmpty() || rows.getLast().validTo() == null) {
            return List.of();
        }
        Span last = rows.getLast().span();
        return apply(employment(employmentId, legalEntityId), List.of(new Reshape(last, new Span(last.id(),
                last.payGroupId(), last.from(), null, last.source(), last.ruleId(), last.reasonCode()))));
    }

    // ============================================================================================ internals

    private Evaluation evaluate(Employment e, LocalDate from, PayGroupRule.Facts facts) {
        List<AssignmentRow> rows = store.lockActive(e.employmentId());
        List<Span> active = spans(rows);
        Optional<Span> cov = AssignmentPlanner.covering(active, from);
        if (cov.isPresent() && !RULE.equals(cov.get().source())) {
            return new Evaluation(e.employmentId(), Outcome.KEPT_OVERRIDE, from, List.of());
        }
        Optional<PayGroupRule> rule = PayGroupRule.resolve(store.usableRules(e.legalEntityId()), facts, from);
        if (rule.isEmpty()) {
            return new Evaluation(e.employmentId(), cov.isPresent() ? Outcome.UNCHANGED : Outcome.NO_MATCHING_RULE,
                    from, List.of());
        }
        UUID group = rule.get().payGroupId();
        if (cov.isPresent() && cov.get().payGroupId().equals(group)) {
            return new Evaluation(e.employmentId(), Outcome.UNCHANGED, from, List.of());
        }
        LocalDate start = from;
        List<UUID> touched = new ArrayList<>(List.of(group));
        cov.ifPresent(c -> touched.add(c.payGroupId()));
        Optional<LocalDate> frozen = store.frozenThrough(touched);
        if (frozen.isPresent() && !frozen.get().isBefore(start)) {
            start = frozen.get().plusDays(1);
        }
        LocalDate end = cov.isPresent() ? cov.get().to() : AssignmentPlanner.nextStart(active, from);
        if (end != null && !end.isAfter(start)) {
            return new Evaluation(e.employmentId(), Outcome.UNCHANGED, from, List.of());
        }
        // when the start moved past a frozen period, the part of the covering row before it stays as it is
        Span placed = new Span(null, group, start, end, RULE, rule.get().id(), null);
        List<AssignmentView> changed = apply(e, AssignmentPlanner.place(active, placed));
        return new Evaluation(e.employmentId(), changed.isEmpty() ? Outcome.UNCHANGED : Outcome.ASSIGNED, start,
                changed);
    }

    private List<AssignmentView> apply(Employment e, List<Change> changes) {
        List<AssignmentView> out = new ArrayList<>();
        for (Change c : changes) {
            UUID id = switch (c) {
                case Reshape r -> {
                    store.update(r.before().id(), e.legalEntityId(), r.after());
                    yield r.before().id();
                }
                case Replace r -> {
                    store.update(r.before().id(), e.legalEntityId(), r.after());
                    yield r.before().id();
                }
                case Cancel x -> {
                    store.cancel(x.row().id());
                    yield x.row().id();
                }
                case Insert i -> store.insert(e.employmentId(), e.legalEntityId(), i.row());
            };
            AssignmentRow row = store.assignment(id).orElseThrow();
            outbox.publish(new PayGroupAssigned(TenantContext.current().tenantId(), row.legalEntityId(), row.id(),
                    row.employmentId(), row.payGroupId(), row.payGroupCode(), row.validFrom(), row.validTo(),
                    row.source(), row.status(), row.version()));
            out.add(view(row));
        }
        return out;
    }

    private static List<Span> spans(List<AssignmentRow> rows) {
        return rows.stream().map(AssignmentRow::span).toList();
    }

    private static boolean overlaps(AssignmentRow r, LocalDate from, LocalDate to) {
        return (to == null || r.validFrom().isBefore(to)) && (r.validTo() == null || r.validTo().isAfter(from));
    }

    private static PayGroupRule.Facts facts(Employment e) {
        return new PayGroupRule.Facts(e.legalEntityId(), e.workerCategoryCode(), e.employeeCategoryCode(),
                e.locationId());
    }

    private Employment employment(UUID employmentId, UUID legalEntityId) {
        return store.employment(employmentId).orElse(new Employment(employmentId, null, legalEntityId, null, null,
                null, null, null, null, null, null));
    }

    private Employment visibleEmployment(UUID employmentId, String permission) {
        Employment e = store.employment(employmentId)
                .orElseThrow(() -> ApiException.notFound("employment", employmentId));
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(e.legalEntityId()))) {
            throw ApiException.notFound("employment", employmentId);
        }
        return e;
    }

    /**
     * Moving an employment that is or was in a confidential group by hand would take it out of its named users' sight:
     * only a user who may see it does that (BR-PAY-120, P19-04). The assignments themselves (no amounts) stay visible.
     */
    private void requireConfidentialAccess(UUID employmentId) {
        if (!access.employmentVisible(employmentId, PayAccess.EVER)) {
            throw ApiException.notFound("employment", employmentId);
        }
    }

    private GroupRow group(UUID id) {
        if (id == null) {
            throw ApiException.unprocessable("pay-group-required", "The pay group is required");
        }
        GroupRow g = groups.group(id).orElseThrow(() -> ApiException.notFound("pay group", id));
        if (!authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(g.spec()
                .legalEntityId()))) {
            throw ApiException.notFound("pay group", id);
        }
        return g;
    }

    private void requireScope(String permission, UUID legalEntityId) {
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope", "The legal entity is outside your data"
                    + " scope");
        }
    }

    private static LocalDate today() {
        return LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
    }

    private static AssignmentView view(AssignmentRow r) {
        return new AssignmentView(r.id(), r.employmentId(), r.payGroupId(), r.payGroupCode(), r.legalEntityId(),
                r.validFrom(), r.validTo(), r.source(), r.ruleId(), r.reasonCode(), r.status(), r.version());
    }

    private static UnassignedView unassignedView(Employment e) {
        return new UnassignedView(e.employmentId(), e.legalEntityId(), e.employeeNo(), e.fullName(), e.status(),
                e.hireDate());
    }
}
