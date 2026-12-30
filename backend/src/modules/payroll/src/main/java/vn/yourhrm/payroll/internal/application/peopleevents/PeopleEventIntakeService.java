package vn.yourhrm.payroll.internal.application.peopleevents;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Service;
import vn.yourhrm.core.api.SettingCatalogue;
import vn.yourhrm.core.api.SettingDefinition;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.run.PayAccess;
import vn.yourhrm.payroll.internal.domain.calc.KernelCodes;
import vn.yourhrm.payroll.internal.domain.calc.PayrollLegalKeys;
import vn.yourhrm.payroll.internal.domain.component.CalcMethod;
import vn.yourhrm.payroll.internal.domain.component.EffectivePeriod;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.component.ComponentStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.payroll.internal.infra.loan.DeductionStore;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore.Intake;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore.NewIntake;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore.Period;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.people.api.AdvanceDeductionRequested;
import vn.yourhrm.people.api.AppraisalFinalised;
import vn.yourhrm.people.api.ExpenseReimbursementApproved;
import vn.yourhrm.people.api.MaterialLiabilityDecided;
import vn.yourhrm.people.api.RewardApproved;
import vn.yourhrm.people.api.TrainingRefundCancelled;
import vn.yourhrm.people.api.TrainingRefundRequested;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters;
import vn.yourhrm.shared.common.id.Ids;

/**
 * People P2 events applied to Payroll (BR-PAY-086 P2, BR-PAY-094; Dev4 pay-p2), each recorded once per business
 * source in {@code pay.people_event_intake} (the inbox dedupes the delivery, the intake the fact):
 * <ul>
 * <li>{@code RewardApproved} (payable): a variable input of the reward's component in the period of its target pay
 * month (REGULAR run unless the tenant rule says BONUS / OFFCYCLE);</li>
 * <li>{@code ExpenseReimbursementApproved}: one variable input per reimbursed pay component (VND only; a component
 * that is not an ACTIVE MANUAL / IMPORT component of the period puts the whole claim to review, nothing is
 * created);</li>
 * <li>{@code AppraisalFinalised}: a quantity input of the tenant's KPI component (score or % of the scale), only when
 * the tenant configures {@code appraisal.componentCode}; otherwise recorded and IGNORED;</li>
 * <li>{@code AdvanceDeductionRequested}: a deduction order ADVANCE of the amount (source
 * {@code people.AdvanceDeductionRequested}, the C&amp;B-entered path of {@code DeductionOrderService} reused, not
 * duplicated: an order C&amp;B already entered for the same advance is linked instead); no consent reference = to
 * review, nothing deducted;</li>
 * <li>{@code TrainingRefundRequested}: a deduction order OTHER of the refund from the termination month (recovered by
 * the final settlement run); {@code TrainingRefundCancelled} cancels it while nothing was recovered, otherwise the
 * intake is put to review;</li>
 * <li>{@code MaterialLiabilityDecided} (decision PAY-P2C-09, BR-PPL-083 / BR-PAY-092): APPROVED opens a deduction
 * order DAMAGE_COMPENSATION of {@code monthlyAmount} a month from {@code firstPayMonth} up to
 * {@code compensationAmount} (source {@value #MATERIAL_LIABILITY}, the liability id and decision number as
 * reference), capped by the kernel at {@code DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT} of the net after SI and PIT
 * ({@code [verify-legal]}, 30 %); a currency other than VND is put to review. CANCELLED cancels the order while nothing
 * was recovered; otherwise the order is ended (COMPLETED, nothing more deducted) and the intake put to review so that
 * C&amp;B decides on a refund;</li>
 * <li>{@code SecondmentChanged}: recorded for C&amp;B review of the pay group / paying legal entity
 * ({@link SecondmentChange}); Payroll never moves the pay group itself.</li>
 * </ul>
 * When the employment has no OPEN period for the month (no pay group yet, period cut off, run already submitted), the
 * intake is PENDING and retried ({@link #retry}, {@link #retryPending}) until a period takes it, the next open month
 * at the latest. Every Payroll row created carries the People source ({@code source_type}, {@code source_ref_id}),
 * which the run copies to {@code result_line.source_ref.sources}. Tenant rules: setting {@value #RULES}.
 */
@Service
public class PeopleEventIntakeService implements SettingCatalogue {

    static final String RULES = "pay.people_event_rules";
    /** How many months after the target month a pending input may still move forward to. */
    static final int LOOKAHEAD_MONTHS = 3;

    public static final String REWARD = "people.RewardApproved";
    public static final String EXPENSE = "people.ExpenseReimbursementApproved";
    public static final String APPRAISAL = "people.AppraisalFinalised";
    public static final String ADVANCE_DEDUCTION = "people.AdvanceDeductionRequested";
    public static final String TRAINING_REFUND = "people.TrainingRefundRequested";
    public static final String TRAINING_REFUND_CANCELLED = "people.TrainingRefundCancelled";
    public static final String SECONDMENT = "people.SecondmentChanged";
    /** PAY-P2C-09: one intake per liability and status (source keys {@code <liabilityId>:APPROVED|CANCELLED}). */
    public static final String MATERIAL_LIABILITY = "people.MaterialLiabilityDecided";

    static final Set<String> RUN_TYPES = Set.of("REGULAR", "OFFCYCLE", "BONUS");

    public record IntakeView(Intake intake, List<Map<String, Object>> inputs, DeductionStore.Order order) {
    }

    private final PeopleEventStore store;
    private final DeductionStore orders;
    private final ComponentStore components;
    private final ProjectionStore projections;
    private final RunStore runs;
    private final ObjectProvider<Settings> settings;
    private final AuthorizationService authz;
    private final PayAccess access;
    private final ObjectProvider<LegalParameters> legal;

    PeopleEventIntakeService(PeopleEventStore store, DeductionStore orders, ComponentStore components,
            ProjectionStore projections, RunStore runs, ObjectProvider<Settings> settings, AuthorizationService authz,
            PayAccess access, ObjectProvider<LegalParameters> legal) {
        this.legal = legal;
        this.store = store;
        this.orders = orders;
        this.components = components;
        this.projections = projections;
        this.runs = runs;
        this.settings = settings;
        this.authz = authz;
        this.access = access;
    }

    @Override
    public String module() {
        return "pay";
    }

    @Override
    public List<SettingDefinition> settings() {
        return List.of(new SettingDefinition(RULES, "JSON", List.of(), Map.of(), Set.of("TENANT", "LEGAL_ENTITY"),
                false, false,
                "Quy tắc áp dụng sự kiện Nhân sự vào lương, ví dụ {\"reward\":{\"runType\":\"REGULAR\"},"
                        + " \"appraisal\":{\"componentCode\":\"KPI_SCORE\",\"value\":\"PERCENT\"},"
                        + " \"advanceDeduction\":{\"componentCode\":\"ADVANCE_RECOVERY\",\"priority\":3},"
                        + " \"trainingRefund\":{\"componentCode\":\"TRAINING_REFUND\"},"
                        + " \"materialLiability\":{\"componentCode\":\"DAMAGE_COMPENSATION\"}}",
                "Rules applying People events to payroll, e.g. {\"reward\":{\"runType\":\"REGULAR\"},"
                        + " \"appraisal\":{\"componentCode\":\"KPI_SCORE\",\"value\":\"PERCENT\"},"
                        + " \"advanceDeduction\":{\"componentCode\":\"ADVANCE_RECOVERY\",\"priority\":3},"
                        + " \"trainingRefund\":{\"componentCode\":\"TRAINING_REFUND\"},"
                        + " \"materialLiability\":{\"componentCode\":\"DAMAGE_COMPENSATION\"}}"));
    }

    // ============================================================================================ events

    /** @return true when the intake row was created (a second delivery of the same source changes nothing) */
    @PayTransactional
    public boolean onReward(RewardApproved e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("rewardType", e.rewardType());
        d.put("rewardLevel", e.rewardLevel());
        d.put("taxable", e.taxable());
        d.put("decisionId", e.decisionId() == null ? null : e.decisionId().toString());
        boolean payable = e.payable() && e.amount() != null && e.amount().signum() > 0;
        LocalDate target = e.targetPayMonth() != null ? e.targetPayMonth() : e.effectiveDate();
        return receive(new NewIntake(REWARD, e.rewardId().toString(), e.rewardId(), e.employmentId(), e.personId(),
                e.legalEntityId(), e.effectiveDate(), month(target), e.amount(), e.currencyCode(),
                upper(e.componentCode()), e.decisionNo(), payable ? "VARIABLE_INPUT" : "NONE", inboxId, d));
    }

    @PayTransactional
    public boolean onExpense(ExpenseReimbursementApproved e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        List<Map<String, Object>> items = new ArrayList<>();
        for (ExpenseReimbursementApproved.Item i : e.items()) {
            Map<String, Object> m = new LinkedHashMap<>();
            m.put("componentCode", upper(i.payComponentCode()));
            m.put("taxable", i.taxable());
            m.put("amount", i.amount());
            items.add(m);
        }
        d.put("items", items);
        d.put("costCentreId", e.costCentreId() == null ? null : e.costCentreId().toString());
        return receive(new NewIntake(EXPENSE, e.claimId().toString(), e.claimId(), e.employmentId(), e.personId(),
                e.legalEntityId(), e.effectiveDate(), month(e.effectiveDate()), e.totalAmount(), e.currencyCode(),
                null, e.claimNo(), items.isEmpty() ? "NONE" : "VARIABLE_INPUT", inboxId, d));
    }

    @PayTransactional
    public boolean onAppraisal(AppraisalFinalised e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("cycleCode", e.cycleCode());
        d.put("appraisalType", e.appraisalType());
        d.put("score", e.score());
        d.put("scoreMax", e.scoreMax());
        d.put("ratingCode", e.ratingCode());
        d.put("periodStart", e.periodStart() == null ? null : e.periodStart().toString());
        d.put("periodEnd", e.periodEnd() == null ? null : e.periodEnd().toString());
        LocalDate target = "MONTHLY_KPI".equals(e.appraisalType()) && e.periodStart() != null ? e.periodStart()
                : e.effectiveDate();
        return receive(new NewIntake(APPRAISAL, e.appraisalId().toString(), e.appraisalId(), e.employmentId(),
                e.personId(), e.legalEntityId(), e.effectiveDate(), month(target), null, null, null, e.cycleCode(),
                e.score() == null ? "NONE" : "KPI_INPUT", inboxId, d));
    }

    @PayTransactional
    public boolean onAdvanceDeduction(AdvanceDeductionRequested e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("reason", e.reason());
        d.put("consentRef", e.consentRef());
        d.put("consentedAt", e.consentedAt() == null ? null : e.consentedAt().toString());
        return receive(new NewIntake(ADVANCE_DEDUCTION, e.advanceId() + ":" + e.reason(), e.advanceId(),
                e.employmentId(), e.personId(), e.legalEntityId(), e.effectiveDate(), month(e.effectiveDate()),
                e.amount(), e.currencyCode(), null, e.advanceNo(), "DEDUCTION_ORDER", inboxId, d));
    }

    @PayTransactional
    public boolean onTrainingRefund(TrainingRefundRequested e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("separationId", e.separationId() == null ? null : e.separationId().toString());
        d.put("refundMethod", e.refundMethod());
        d.put("commitmentStart", e.commitmentStart() == null ? null : e.commitmentStart().toString());
        d.put("commitmentEnd", e.commitmentEnd() == null ? null : e.commitmentEnd().toString());
        return receive(new NewIntake(TRAINING_REFUND, refundKey(e.bondId(), e.separationId()), e.bondId(),
                e.employmentId(), e.personId(), e.legalEntityId(), e.effectiveDate(), month(e.effectiveDate()),
                e.refundAmount(), e.currencyCode(), null, null, "DEDUCTION_ORDER", inboxId, d));
    }

    @PayTransactional
    public boolean onTrainingRefundCancelled(TrainingRefundCancelled e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("reason", e.reason());
        d.put("separationId", e.separationId() == null ? null : e.separationId().toString());
        return receive(new NewIntake(TRAINING_REFUND_CANCELLED, refundKey(e.bondId(), e.separationId()), e.bondId(),
                e.employmentId(), e.personId(), e.legalEntityId(), e.effectiveDate(), month(e.effectiveDate()),
                null, null, null, null, "CANCEL_ORDER", inboxId, d));
    }

    /** PAY-P2C-09: APPROVED opens a DAMAGE_COMPENSATION order, CANCELLED cancels / ends it. */
    @PayTransactional
    public boolean onMaterialLiability(MaterialLiabilityDecided e, UUID inboxId) {
        boolean cancelled = "CANCELLED".equals(e.status());
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("status", e.status());
        d.put("decisionId", e.decisionId() == null ? null : e.decisionId().toString());
        d.put("monthlyAmount", e.monthlyAmount());
        d.put("instalmentCount", e.instalmentCount());
        d.put("firstPayMonth", e.firstPayMonth() == null ? null : e.firstPayMonth().toString());
        LocalDate target = e.firstPayMonth() != null ? e.firstPayMonth() : e.effectiveDate();
        return receive(new NewIntake(MATERIAL_LIABILITY, e.liabilityId() + ":" + (cancelled ? "CANCELLED"
                : "APPROVED"), e.liabilityId(), e.employmentId(), e.personId(), e.legalEntityId(), e.effectiveDate(),
                month(target), cancelled ? null : e.compensationAmount(), e.currencyCode(), null, e.decisionNo(),
                cancelled ? "CANCEL_ORDER" : "DEDUCTION_ORDER", inboxId, d));
    }

    @PayTransactional
    public boolean onSecondment(SecondmentChange e, UUID inboxId) {
        Map<String, Object> d = new LinkedHashMap<>();
        d.put("status", e.status());
        d.put("hostLegalEntityId", e.hostLegalEntityId() == null ? null : e.hostLegalEntityId().toString());
        d.put("startDate", e.startDate() == null ? null : e.startDate().toString());
        d.put("endDate", e.endDate() == null ? null : e.endDate().toString());
        d.put("payBy", e.payBy());
        d.put("payingLegalEntityId", e.payingLegalEntityId() == null ? null : e.payingLegalEntityId().toString());
        d.put("costRecharge", e.costRecharge());
        return receive(new NewIntake(SECONDMENT, e.secondmentId() + ":" + e.status(), e.secondmentId(),
                e.employmentId(), e.personId(), e.legalEntityId(), e.effectiveDate(), month(e.effectiveDate()),
                null, null, null, null, "SECONDMENT", inboxId, d));
    }

    // ============================================================================================ C&B

    @PayTransactional(readOnly = true)
    public List<Intake> list(UUID legalEntityId, UUID employmentId, String status, String eventType) {
        if (legalEntityId != null && !can(PayrollPermissions.PEOPLE_EVENT_VIEW, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId);
        }
        List<Intake> rows = store.list(legalEntityId, employmentId, upper(status), blank(eventType), 500).stream()
                .filter(i -> i.legalEntityId() != null && can(PayrollPermissions.PEOPLE_EVENT_VIEW,
                        i.legalEntityId()))
                .toList();
        return access.visible(rows, Intake::employmentId, i -> PayAccess.EVER);
    }

    @PayTransactional(readOnly = true)
    public IntakeView get(UUID id) {
        return view(visible(id, PayrollPermissions.PEOPLE_EVENT_VIEW, false));
    }

    /** Applies a PENDING / FAILED / NEEDS_REVIEW intake again (after C&amp;B fixed the component or pay group). */
    @PayTransactional
    public IntakeView retry(UUID id) {
        Intake i = visible(id, PayrollPermissions.PEOPLE_EVENT_UPDATE, true);
        if (!Set.of("PENDING", "FAILED", "NEEDS_REVIEW", "RECEIVED").contains(i.status())) {
            throw ApiException.conflict("intake-final", "The event is " + i.status());
        }
        apply(i);
        return view(store.find(id, false).orElseThrow());
    }

    /** Marks an intake IGNORED (C&amp;B handles it by hand); a reason is required. */
    @PayTransactional
    public IntakeView ignore(UUID id, String reason) {
        Intake i = visible(id, PayrollPermissions.PEOPLE_EVENT_UPDATE, true);
        if ("APPLIED".equals(i.status()) || "CANCELLED".equals(i.status())) {
            throw ApiException.conflict("intake-final", "The event is " + i.status());
        }
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "The reason is required");
        }
        store.outcome(i.id(), "IGNORED", i.payPeriodId(), null, i.appliedKind(), i.appliedRefId(), reason.strip());
        return view(store.find(id, false).orElseThrow());
    }

    /** Retries every PENDING intake of the tenant (no user scope: the nightly job, or C&amp;B after a calendar). */
    @PayTransactional
    public int retryPending() {
        int applied = 0;
        for (Intake i : store.pending(500)) {
            apply(store.find(i.id(), true).orElseThrow());
            if ("APPLIED".equals(store.find(i.id(), false).map(Intake::status).orElse(""))) {
                applied++;
            }
        }
        return applied;
    }

    // ============================================================================================ apply

    private boolean receive(NewIntake n) {
        Optional<UUID> id = store.insert(n);
        if (id.isEmpty()) {
            return false;
        }
        apply(store.find(id.get(), true).orElseThrow());
        return true;
    }

    private record Outcome(String status, UUID periodId, LocalDate month, String kind, UUID ref, String message) {

        static Outcome of(String status, String message) {
            return new Outcome(status, null, null, null, null, message);
        }
    }

    private void apply(Intake i) {
        Outcome o;
        try {
            o = switch (i.eventType()) {
                case REWARD -> reward(i);
                case EXPENSE -> expense(i);
                case APPRAISAL -> appraisal(i);
                case ADVANCE_DEDUCTION -> advanceDeduction(i);
                case TRAINING_REFUND -> trainingRefund(i);
                case TRAINING_REFUND_CANCELLED -> trainingRefundCancelled(i);
                case MATERIAL_LIABILITY -> "CANCEL_ORDER".equals(i.action()) ? liabilityCancelled(i) : liability(i);
                case SECONDMENT -> Outcome.of("NEEDS_REVIEW", "Biệt phái: kiểm tra nhóm trả lương / đơn vị chi trả"
                        + " của nhân viên");
                default -> Outcome.of("IGNORED", "Unknown event type");
            };
        } catch (ApiException ex) {
            o = Outcome.of("NEEDS_REVIEW", ex.getMessage());
        }
        store.outcome(i.id(), o.status(), o.periodId(), o.month(), o.kind(), o.ref(), o.message());
    }

    private Outcome reward(Intake i) {
        if ("NONE".equals(i.action())) {
            return Outcome.of("IGNORED", "Not a payable cash reward");
        }
        Map<String, Object> rule = rule(i, "reward");
        String code = i.componentCode() != null ? i.componentCode() : upper(str(rule.get("componentCode")));
        String runType = upper(str(rule.getOrDefault("runType", "REGULAR")));
        if (!RUN_TYPES.contains(runType)) {
            runType = "REGULAR";
        }
        return inputs(i, runType, List.of(new Item(code, null, i.amount())), "REWARD");
    }

    private Outcome expense(Intake i) {
        if ("NONE".equals(i.action())) {
            return Outcome.of("IGNORED", "No line reimbursed through payroll");
        }
        @SuppressWarnings("unchecked")
        List<Map<String, Object>> raw = (List<Map<String, Object>>) i.details().getOrDefault("items", List.of());
        List<Item> items = new ArrayList<>();
        for (Map<String, Object> m : raw) {
            BigDecimal amount = m.get("amount") == null ? null : new BigDecimal(m.get("amount").toString());
            if (amount != null && amount.signum() > 0) {
                items.add(new Item(str(m.get("componentCode")), null, amount));
            }
        }
        if (items.isEmpty()) {
            return Outcome.of("IGNORED", "No amount to reimburse");
        }
        return inputs(i, "REGULAR", items, "EXPENSE");
    }

    private Outcome appraisal(Intake i) {
        Map<String, Object> rule = rule(i, "appraisal");
        String code = upper(str(rule.get("componentCode")));
        if (code == null || "NONE".equals(i.action())) {
            return Outcome.of("IGNORED", "No KPI component configured (" + RULES + ".appraisal.componentCode)");
        }
        BigDecimal score = new BigDecimal(i.details().get("score").toString());
        Object max = i.details().get("scoreMax");
        BigDecimal qty = score;
        if ("PERCENT".equalsIgnoreCase(str(rule.get("value")))) {
            if (max == null || new BigDecimal(max.toString()).signum() <= 0) {
                return Outcome.of("NEEDS_REVIEW", "The appraisal has no score scale to compute a percentage");
            }
            qty = score.multiply(BigDecimal.valueOf(100)).divide(new BigDecimal(max.toString()), 4,
                    RoundingMode.HALF_UP);
        }
        return inputs(i, "REGULAR", List.of(new Item(code, qty, null)), "KPI");
    }

    private record Item(String componentCode, BigDecimal qty, BigDecimal amount) {
    }

    /** All the items as variable inputs of one open period (all or nothing). */
    private Outcome inputs(Intake i, String runType, List<Item> items, String sourceType) {
        if (i.currencyCode() != null && !"VND".equals(i.currencyCode()) && items.stream()
                .anyMatch(x -> x.amount() != null)) {
            // BR-PAY-013 converts agreed salaries only (FxService); a variable input is VND, so a foreign-currency
            // amount from People waits for C&B, who enters the VND amount (P2C: no automatic conversion here)
            return Outcome.of("NEEDS_REVIEW", "Currency " + i.currencyCode() + " is not VND");
        }
        if (i.employmentId() == null || projections.profile(i.employmentId()).isEmpty()) {
            return Outcome.of("PENDING", "The employment is not known to Payroll yet");
        }
        Period p = period(i.employmentId(), i.targetMonth(), runType).orElse(null);
        if (p == null) {
            return Outcome.of("PENDING", "No OPEN pay period of the employment's pay group from "
                    + i.targetMonth() + " (pay group, calendar or cut-off)");
        }
        List<UUID> ids = new ArrayList<>();
        Map<String, UUID> resolved = new LinkedHashMap<>();
        for (Item it : items) {
            UUID c = it.componentCode() == null ? null : resolved.computeIfAbsent(it.componentCode(),
                    code -> variableComponent(code, p).orElse(null));
            if (c == null) {
                return Outcome.of("NEEDS_REVIEW", "Component " + it.componentCode() + " is not an ACTIVE MANUAL or"
                        + " IMPORT component in force in " + p.periodMonth());
            }
        }
        for (Item it : items) {
            ids.add(store.insertInput(p.id(), i.employmentId(), resolved.get(it.componentCode()), it.qty(),
                    it.amount(), null, runType, sourceType, i.sourceRefId()));
        }
        String note = null;
        if (REWARD.equals(i.eventType()) && Boolean.FALSE.equals(i.details().get("taxable"))) {
            note = "People marks the reward PIT-exempt: the component's PIT treatment applies; check it";
        }
        return new Outcome("APPLIED", p.id(), p.periodMonth(), "VARIABLE_INPUT", ids.getFirst(), note);
    }

    private Outcome advanceDeduction(Intake i) {
        Object consent = i.details().get("consentRef");
        if (consent == null || consent.toString().isBlank()) {
            return Outcome.of("NEEDS_REVIEW", "No consent of the employee to deduct the advance from pay");
        }
        if (i.amount() == null || i.amount().signum() <= 0) {
            return Outcome.of("IGNORED", "Nothing to recover");
        }
        Optional<DeductionStore.Order> existing = existingOrder(i, "people.AdvanceDeductionRequested");
        if (existing.isPresent()) {
            return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", existing.get().id(),
                    "An order for this advance was already entered; linked");
        }
        Map<String, Object> rule = rule(i, "advanceDeduction");
        String code = upper(str(rule.get("componentCode")));
        UUID component = code == null ? runs.componentIds(Map.of(KernelCodes.ADVANCE_RECOVERY, "DEDUCTION"))
                .get(KernelCodes.ADVANCE_RECOVERY) : deductionComponent(code);
        int priority = rule.get("priority") == null ? 3 : Integer.parseInt(rule.get("priority").toString());
        return order(i, "ADVANCE", component, priority, "people.AdvanceDeductionRequested");
    }

    private Outcome trainingRefund(Intake i) {
        if (i.amount() == null || i.amount().signum() <= 0) {
            return Outcome.of("IGNORED", "Nothing to refund");
        }
        if (i.currencyCode() != null && !"VND".equals(i.currencyCode())) {
            return Outcome.of("NEEDS_REVIEW", "Currency " + i.currencyCode() + " is not VND");
        }
        Optional<DeductionStore.Order> existing = existingOrder(i, "people.TrainingRefundRequested");
        if (existing.isPresent()) {
            return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", existing.get().id(), null);
        }
        Map<String, Object> rule = rule(i, "trainingRefund");
        String code = upper(str(rule.get("componentCode")));
        UUID component = code == null
                ? store.ensureDeductionComponent("TRAINING_REFUND", "Hoàn trả chi phí đào tạo", "Training refund")
                : deductionComponent(code);
        return order(i, "OTHER", component, 5, "people.TrainingRefundRequested");
    }

    private Outcome trainingRefundCancelled(Intake i) {
        Intake requested = store.bySource(TRAINING_REFUND, i.sourceKey()).orElse(null);
        if (requested == null || requested.appliedRefId() == null) {
            if (requested != null) {
                store.outcome(requested.id(), "CANCELLED", requested.payPeriodId(), null, null, null,
                        "Cancelled by People before it was applied");
            }
            return Outcome.of("APPLIED", "No refund order to cancel");
        }
        DeductionStore.Order o = orders.find(requested.appliedRefId(), true).orElse(null);
        if (o == null || "CANCELLED".equals(o.status())) {
            return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", requested.appliedRefId(), null);
        }
        if (o.recoveredAmount().signum() > 0 || "COMPLETED".equals(o.status())) {
            return new Outcome("NEEDS_REVIEW", null, null, "DEDUCTION_ORDER", o.id(),
                    "Part of the refund was already recovered by an approved run: refund it by hand");
        }
        orders.setStatus(o.id(), o.version(), "CANCELLED");
        store.outcome(requested.id(), "CANCELLED", requested.payPeriodId(), null, requested.appliedKind(),
                requested.appliedRefId(), "Cancelled by " + i.details().get("reason"));
        return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", o.id(), null);
    }

    /** PAY-P2C-09: the DAMAGE_COMPENSATION order of an approved material liability (VND only). */
    private Outcome liability(Intake i) {
        if (i.amount() == null || i.amount().signum() <= 0) {
            return Outcome.of("IGNORED", "Nothing to compensate");
        }
        if (i.currencyCode() != null && !"VND".equals(i.currencyCode())) {
            return Outcome.of("NEEDS_REVIEW", "Currency " + i.currencyCode() + " is not VND");
        }
        Optional<DeductionStore.Order> existing = existingOrder(i, MATERIAL_LIABILITY);
        if (existing.isPresent()) {
            return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", existing.get().id(), null);
        }
        Object raw = i.details().get("monthlyAmount");
        BigDecimal monthly = raw == null ? null : new BigDecimal(raw.toString());
        if (monthly == null || monthly.signum() <= 0) {
            monthly = i.amount(); // no instalment plan: as much as the cap allows each month
        }
        // the order carries the legal cap (DB rule of a DAMAGE_COMPENSATION order); the kernel applies it again
        BigDecimal cap = damageCap(i.legalEntityId(), i.targetMonth());
        if (cap == null) {
            return Outcome.of("NEEDS_REVIEW", "Legal parameter " + PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT
                    + " is not defined");
        }
        Map<String, Object> rule = rule(i, "materialLiability");
        String code = upper(str(rule.get("componentCode")));
        UUID component = code == null ? store.ensureDeductionComponent("DAMAGE_COMPENSATION",
                "Bồi thường thiệt hại vật chất", "Material damage compensation") : deductionComponent(code);
        return order(i, "DAMAGE_COMPENSATION", component, 2, MATERIAL_LIABILITY, monthly.min(i.amount()), cap);
    }

    private BigDecimal damageCap(UUID le, LocalDate asOf) {
        LegalParameters lp = legal.getIfAvailable();
        if (lp == null || le == null || asOf == null) {
            return null;
        }
        return lp.value(PayrollLegalKeys.DEDUCTION_DAMAGE_CAP_PCT, new LegalParameters.Scope(le, null), asOf)
                .map(v -> new BigDecimal(v.value().toString())).orElse(null);
    }

    /**
     * PAY-P2C-09: a cancelled liability. Nothing recovered yet: the order is cancelled. Part recovered by an approved
     * run: the order is ended (COMPLETED, nothing more deducted) and the cancellation put to review (refund by hand).
     */
    private Outcome liabilityCancelled(Intake i) {
        Intake approved = store.bySource(MATERIAL_LIABILITY, i.sourceRefId() + ":APPROVED").orElse(null);
        if (approved == null || approved.appliedRefId() == null) {
            if (approved != null && !"CANCELLED".equals(approved.status())) {
                store.outcome(approved.id(), "CANCELLED", approved.payPeriodId(), null, null, null,
                        "Cancelled by People before it was applied");
            }
            return Outcome.of("APPLIED", "No compensation order to cancel");
        }
        DeductionStore.Order o = orders.find(approved.appliedRefId(), true).orElse(null);
        if (o == null || "CANCELLED".equals(o.status())) {
            return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", approved.appliedRefId(), null);
        }
        if (o.recoveredAmount().signum() > 0 || "COMPLETED".equals(o.status())) {
            if (!"COMPLETED".equals(o.status()) && !orders.setStatus(o.id(), o.version(), "COMPLETED")) {
                throw ApiException.conflict("stale-version", "The deduction order was changed meanwhile");
            }
            return new Outcome("NEEDS_REVIEW", null, null, "DEDUCTION_ORDER", o.id(), "The liability was cancelled"
                    + " after part of it was recovered by an approved run: the order is ended; decide on a refund");
        }
        if (!orders.setStatus(o.id(), o.version(), "CANCELLED")) {
            throw ApiException.conflict("stale-version", "The deduction order was changed meanwhile");
        }
        store.outcome(approved.id(), "CANCELLED", approved.payPeriodId(), null, approved.appliedKind(),
                approved.appliedRefId(), "Cancelled by People");
        return new Outcome("APPLIED", null, null, "DEDUCTION_ORDER", o.id(), null);
    }

    private Outcome order(Intake i, String type, UUID component, int priority, String sourceType) {
        return order(i, type, component, priority, sourceType, i.amount(), null);
    }

    /** A FIXED order of {@code monthly} a month from the target month up to the intake's amount. */
    private Outcome order(Intake i, String type, UUID component, int priority, String sourceType,
            BigDecimal monthly, BigDecimal capPct) {
        if (i.employmentId() == null || projections.profile(i.employmentId()).isEmpty()) {
            return Outcome.of("PENDING", "The employment is not known to Payroll yet");
        }
        UUID id = Ids.newId();
        orders.insert(new DeductionStore.NewOrder(id, i.employmentId(), i.legalEntityId(), type, component, "FIXED",
                monthly, null, capPct, i.amount(), priority, i.targetMonth(), null, sourceType, i.sourceRefId(),
                i.referenceNo(), "People event " + i.eventType()));
        return new Outcome("APPLIED", null, i.targetMonth(), "DEDUCTION_ORDER", id, null);
    }

    private Optional<DeductionStore.Order> existingOrder(Intake i, String sourceType) {
        return orders.list(i.employmentId(), null, null).stream()
                .filter(o -> sourceType.equals(o.sourceType()) && i.sourceRefId().equals(o.sourceRefId())
                        && !"CANCELLED".equals(o.status()))
                .findFirst();
    }

    private UUID deductionComponent(String code) {
        Object[] c = store.component(code).orElse(null);
        if (c == null || !"DEDUCTION".equals(c[1]) || !"ACTIVE".equals(c[2])) {
            throw ApiException.unprocessable("invalid-deduction-component", "Component " + code
                    + " is not an ACTIVE DEDUCTION component");
        }
        return (UUID) c[0];
    }

    /** The open period of the target month, or of a later month (at most {@value #LOOKAHEAD_MONTHS} ahead). */
    private Optional<Period> period(UUID employmentId, LocalDate month, String runType) {
        LocalDate m = month;
        for (int k = 0; k <= LOOKAHEAD_MONTHS; k++, m = m.plusMonths(1)) {
            Optional<Period> p = store.openPeriod(employmentId, m, runType);
            if (p.isPresent()) {
                return p;
            }
        }
        return Optional.empty();
    }

    private Optional<UUID> variableComponent(String code, Period period) {
        EffectivePeriod window = EffectivePeriod.ofInclusive(period.periodStart(), period.periodEnd());
        return components.components(null, "ACTIVE").stream().filter(c -> c.data().code().equals(code))
                .filter(c -> components.activeVersions(c.id()).stream()
                        .filter(v -> v.spec().period().overlaps(window))
                        .anyMatch(v -> v.spec().calc().method() == CalcMethod.MANUAL
                                || v.spec().calc().method() == CalcMethod.IMPORT))
                .map(ComponentStore.ComponentRow::id).findFirst();
    }

    @SuppressWarnings("unchecked")
    private Map<String, Object> rule(Intake i, String name) {
        Settings s = settings.getIfAvailable();
        if (s == null) {
            return Map.of();
        }
        try {
            Object v = s.value(RULES, new Settings.Scope(i.legalEntityId(), null),
                    i.effectiveDate() == null ? LocalDate.now() : i.effectiveDate());
            if (v instanceof Map<?, ?> m && m.get(name) instanceof Map<?, ?> r) {
                return (Map<String, Object>) r;
            }
        } catch (RuntimeException ex) {
            return Map.of();
        }
        return Map.of();
    }

    // ============================================================================================ helpers

    private Intake visible(UUID id, String permission, boolean lock) {
        Intake i = store.find(id, lock).orElse(null);
        if (i == null || i.legalEntityId() == null || !can(permission, i.legalEntityId())
                || i.employmentId() != null && !access.employmentVisible(i.employmentId(), PayAccess.EVER)) {
            throw ApiException.notFound("people event", id);
        }
        return i;
    }

    private IntakeView view(Intake i) {
        List<Map<String, Object>> inputs = "VARIABLE_INPUT".equals(i.appliedKind()) || "KPI_INPUT".equals(i.action())
                ? store.inputsOf(sourceType(i.eventType()), i.sourceRefId()) : List.of();
        DeductionStore.Order o = "DEDUCTION_ORDER".equals(i.appliedKind()) && i.appliedRefId() != null
                ? orders.find(i.appliedRefId(), false).orElse(null) : null;
        return new IntakeView(i, inputs, o);
    }

    private static String sourceType(String eventType) {
        return switch (eventType) {
            case REWARD -> "REWARD";
            case EXPENSE -> "EXPENSE";
            case APPRAISAL -> "KPI";
            default -> eventType;
        };
    }

    private boolean can(String permission, UUID legalEntityId) {
        return authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private static String refundKey(UUID bondId, UUID separationId) {
        return bondId + ":" + (separationId == null ? "-" : separationId);
    }

    private static LocalDate month(LocalDate d) {
        return d == null ? null : d.withDayOfMonth(1);
    }

    private static String str(Object o) {
        return o == null ? null : o.toString();
    }

    private static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }
}
