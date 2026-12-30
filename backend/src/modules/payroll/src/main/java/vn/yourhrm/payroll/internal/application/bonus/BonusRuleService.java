package vn.yourhrm.payroll.internal.application.bonus;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Set;
import java.util.UUID;
import org.springframework.dao.DuplicateKeyException;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.input.VariableInputService;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.BatchView;
import vn.yourhrm.payroll.internal.application.input.VariableInputService.RowInput;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Facts;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Result;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.bonus.BonusStore;
import vn.yourhrm.payroll.internal.infra.bonus.BonusStore.EligibilityRow;
import vn.yourhrm.payroll.internal.infra.bonus.BonusStore.RuleRow;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The 13th-month / Tết bonus rules (BR-PAY-070/077 P2, R2-14; rules in {@link BonusRules}): their configuration, the
 * eligibility list of a rule x bonus year x legal entity (computed from Payroll's People projections, recomputable
 * until applied) and its application as BONUS variable inputs of a pay period, which the BONUS run (subtype
 * THIRTEENTH_MONTH / TET_BONUS) then pays with the usual PIT. A tenant-wide rule needs the permission tenant-wide, a
 * legal entity's rule the permission on that legal entity.
 */
@Service
public class BonusRuleService {

    public record RuleRequest(String code, String nameVi, String nameEn, String bonusKind, UUID legalEntityId,
            String componentCode, String basisKind, BigDecimal fixedAmount, BigDecimal multiplier,
            Integer minServiceMonths, List<String> excludedWorkerCategories, List<String> excludedContractTypes,
            String leaverPolicy, String prorationMethod, Integer monthMinDays, Integer roundingUnit,
            Boolean settlementProrata, String status, LocalDate validFrom, LocalDate validTo, String note,
            Integer version) {
    }

    public record ComputeRequest(int year, LocalDate referenceDate, UUID legalEntityId) {
    }

    public record Summary(UUID ruleId, int year, UUID legalEntityId, int employees, int eligible,
            BigDecimal totalAmount, List<EligibilityRow> rows) {
    }

    public record ApplyResult(UUID ruleId, int year, UUID payPeriodId, UUID inputBatchId, int applied,
            BigDecimal totalAmount) {
    }

    private final BonusStore store;
    private final ProjectionStore projections;
    private final VariableInputService inputs;
    private final AuthorizationService authz;

    BonusRuleService(BonusStore store, ProjectionStore projections, VariableInputService inputs,
            AuthorizationService authz) {
        this.store = store;
        this.projections = projections;
        this.inputs = inputs;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public List<RuleRow> rules() {
        return store.rules().stream().filter(r -> allowed(PayrollPermissions.BONUS_RULE_VIEW, r.legalEntityId()))
                .toList();
    }

    @PayTransactional(readOnly = true)
    public RuleRow get(UUID id) {
        return visible(id, PayrollPermissions.BONUS_RULE_VIEW);
    }

    @PayTransactional
    public RuleRow create(RuleRequest req) {
        RuleRow r = validated(req, null);
        require(r.legalEntityId());
        try {
            return store.rule(store.insert(r)).orElseThrow();
        } catch (DuplicateKeyException e) {
            throw ApiException.conflict("bonus-rule-exists", "A bonus rule with code " + r.code() + " exists");
        }
    }

    @PayTransactional
    public RuleRow update(UUID id, RuleRequest req) {
        RuleRow current = visible(id, PayrollPermissions.BONUS_RULE_UPDATE);
        RuleRow r = validated(req, current);
        require(r.legalEntityId());
        int version = req.version() == null ? current.version() : req.version();
        if (!store.update(id, r, version)) {
            throw ApiException.conflict("stale-version", "The bonus rule was changed; reload it");
        }
        return store.rule(id).orElseThrow();
    }

    /** Computes (again) the list of a rule x year for one legal entity; employments already APPLIED are kept. */
    @PayTransactional
    public Summary compute(UUID ruleId, ComputeRequest req) {
        RuleRow rule = visible(ruleId, PayrollPermissions.BONUS_RULE_UPDATE);
        UUID le = rule.legalEntityId() != null ? rule.legalEntityId() : req == null ? null : req.legalEntityId();
        if (req == null || le == null || req.year() < 2000 || req.year() > 2100) {
            throw ApiException.unprocessable("bonus-compute-fields", "The bonus year and, for a tenant-wide rule, the"
                    + " legal entity are required");
        }
        if (rule.legalEntityId() != null && req.legalEntityId() != null && !rule.legalEntityId()
                .equals(req.legalEntityId())) {
            throw ApiException.unprocessable("bonus-rule-legal-entity", "The rule is for another legal entity");
        }
        if (!"ACTIVE".equals(rule.status())) {
            throw ApiException.conflict("bonus-rule-inactive", "The bonus rule is INACTIVE");
        }
        require(le);
        int year = req.year();
        LocalDate reference = req.referenceDate() == null ? LocalDate.of(year, 12, 31) : req.referenceDate();
        Set<UUID> applied = new HashSet<>();
        store.eligibility(ruleId, year, le).stream().filter(e -> "APPLIED".equals(e.status()))
                .forEach(e -> applied.add(e.employmentId()));
        store.supersedeComputed(ruleId, year, le);
        BonusRules.Rule policy = rule.rule();
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate to = LocalDate.of(year, 12, 31);
        for (ProjectionStore.ProfileRow p : projections.profilesOf(le, from, to)) {
            if (applied.contains(p.employmentId())) {
                continue;
            }
            Result r = BonusRules.evaluate(policy, facts(p, from, to), year, reference);
            store.insertEligibility(ruleId, year, reference, p.employmentId(), le, p.employeeNo(), r);
        }
        return summary(rule, year, le);
    }

    @PayTransactional(readOnly = true)
    public Summary eligibility(UUID ruleId, int year, UUID legalEntityId) {
        RuleRow rule = visible(ruleId, PayrollPermissions.BONUS_RULE_VIEW);
        UUID le = rule.legalEntityId() != null ? rule.legalEntityId() : legalEntityId;
        if (le != null && !allowed(PayrollPermissions.BONUS_RULE_VIEW, le)) {
            throw ApiException.notFound("legal entity", le);
        }
        return summary(rule, year, le);
    }

    /** The eligible COMPUTED rows of the list become BONUS variable inputs of the period (one MANUAL batch). */
    @PayTransactional
    public ApplyResult apply(UUID ruleId, int year, UUID legalEntityId, UUID payPeriodId) {
        RuleRow rule = visible(ruleId, PayrollPermissions.BONUS_RULE_UPDATE);
        UUID le = rule.legalEntityId() != null ? rule.legalEntityId() : legalEntityId;
        if (le == null || payPeriodId == null) {
            throw ApiException.unprocessable("bonus-apply-fields", "The pay period and, for a tenant-wide rule, the"
                    + " legal entity are required");
        }
        require(le);
        List<EligibilityRow> rows = store.eligibility(ruleId, year, le).stream()
                .filter(e -> "COMPUTED".equals(e.status()) && e.eligible() && e.amount().signum() > 0).toList();
        if (rows.isEmpty()) {
            throw ApiException.conflict("bonus-nothing-to-apply", "No eligible amount is waiting to be applied;"
                    + " compute the list first");
        }
        List<RowInput> in = new ArrayList<>();
        BigDecimal total = BigDecimal.ZERO;
        for (EligibilityRow e : rows) {
            in.add(new RowInput(e.employmentId(), null, rule.componentCode(), null, null, e.amount(), null, "BONUS",
                    "BONUS_RULE"));
            total = total.add(e.amount());
        }
        BatchView batch = inputs.enter(payPeriodId, in);
        int n = store.applied(rows.stream().map(EligibilityRow::id).toList(), payPeriodId, batch.id());
        return new ApplyResult(ruleId, year, payPeriodId, batch.id(), n, total);
    }

    private Summary summary(RuleRow rule, int year, UUID le) {
        List<EligibilityRow> rows = store.eligibility(rule.id(), year, le).stream()
                .filter(e -> le != null || allowed(PayrollPermissions.BONUS_RULE_VIEW, e.legalEntityId())).toList();
        int eligible = 0;
        BigDecimal total = BigDecimal.ZERO;
        for (EligibilityRow e : rows) {
            if (e.eligible()) {
                eligible++;
                total = total.add(e.amount());
            }
        }
        return new Summary(rule.id(), year, le, rows.size(), eligible, total, rows);
    }

    Facts facts(ProjectionStore.ProfileRow p, LocalDate from, LocalDate to) {
        List<BonusRules.Salary> salaries = projections.salaries(p.employmentId(), from, to).stream()
                .map(s -> new BonusRules.Salary(s.validFrom(), s.validTo(), s.baseSalaryAmount())).toList();
        return new Facts(p.employmentId(), p.hireDate(), p.endDate(), p.workerCategoryCode(), p.contractTypeCode(),
                salaries);
    }

    private RuleRow visible(UUID id, String permission) {
        return store.rule(id).filter(r -> allowed(permission, r.legalEntityId()))
                .orElseThrow(() -> ApiException.notFound("bonus rule", id));
    }

    private RuleRow validated(RuleRequest req, RuleRow current) {
        if (req == null) {
            throw ApiException.unprocessable("bonus-rule-fields", "The rule is required");
        }
        String code = current != null ? current.code() : upper(req.code());
        if (code == null || !code.matches("^[A-Z][A-Z0-9_]{1,39}$")) {
            throw ApiException.unprocessable("invalid-bonus-rule-code", "The code is 2-40 capital letters, digits or _");
        }
        if (req.nameVi() == null || req.nameVi().isBlank()) {
            throw ApiException.unprocessable("bonus-rule-name-required", "The Vietnamese name is required");
        }
        String kind = upper(req.bonusKind());
        if (!BonusRules.KINDS.contains(kind)) {
            throw ApiException.unprocessable("invalid-bonus-kind", "The kind is THIRTEENTH_MONTH or TET_BONUS");
        }
        String basis = upper(req.basisKind());
        if (!BonusRules.BASES.contains(basis)) {
            throw ApiException.unprocessable("invalid-bonus-basis", "The basis is one of " + BonusRules.BASES);
        }
        if (BonusRules.FIXED_AMOUNT.equals(basis) && (req.fixedAmount() == null || req.fixedAmount().signum() < 0)) {
            throw ApiException.unprocessable("bonus-fixed-amount-required", "A fixed amount of 0 or more is required");
        }
        BigDecimal multiplier = req.multiplier() == null ? BigDecimal.ONE : req.multiplier();
        if (multiplier.signum() < 0) {
            throw ApiException.unprocessable("invalid-bonus-multiplier", "The multiplier is 0 or more");
        }
        String leaver = req.leaverPolicy() == null ? BonusRules.EXCLUDED : upper(req.leaverPolicy());
        String proration = req.prorationMethod() == null ? BonusRules.NONE : upper(req.prorationMethod());
        if (!BonusRules.LEAVER_POLICIES.contains(leaver) || !BonusRules.PRORATIONS.contains(proration)) {
            throw ApiException.unprocessable("invalid-bonus-proration", "Leavers EXCLUDED / PRORATED; proration"
                    + " NONE / MONTHS_WORKED / DAYS_WORKED");
        }
        int minService = req.minServiceMonths() == null ? 0 : req.minServiceMonths();
        int minDays = req.monthMinDays() == null ? 15 : req.monthMinDays();
        int rounding = req.roundingUnit() == null ? 1000 : req.roundingUnit();
        if (minService < 0 || minDays < 0 || minDays > 31 || rounding < 1) {
            throw ApiException.unprocessable("invalid-bonus-limits", "Service months >= 0, month days 0-31,"
                    + " rounding unit >= 1");
        }
        String component = upper(req.componentCode());
        if (component == null || !store.componentExists(component)) {
            throw ApiException.unprocessable("bonus-component-unknown", "No active pay component " + component);
        }
        if (req.validFrom() == null || (req.validTo() != null && !req.validTo().isAfter(req.validFrom()))) {
            throw ApiException.unprocessable("invalid-bonus-validity", "valid_from is required, valid_to after it");
        }
        String status = req.status() == null ? "ACTIVE" : upper(req.status());
        if (!"ACTIVE".equals(status) && !"INACTIVE".equals(status)) {
            throw ApiException.unprocessable("invalid-bonus-status", "The status is ACTIVE or INACTIVE");
        }
        boolean settlement = Boolean.TRUE.equals(req.settlementProrata());
        if (settlement && !BonusRules.THIRTEENTH_MONTH.equals(kind)) {
            throw ApiException.unprocessable("bonus-settlement-13th-only", "Only a 13th-month rule is prorated in the"
                    + " final settlement");
        }
        return new RuleRow(current == null ? null : current.id(), code, req.nameVi().strip(),
                blank(req.nameEn()), kind, req.legalEntityId(), component, basis,
                BonusRules.FIXED_AMOUNT.equals(basis) ? req.fixedAmount() : null, multiplier, minService,
                codes(req.excludedWorkerCategories()), codes(req.excludedContractTypes()), leaver, proration, minDays,
                rounding, settlement, status, req.validFrom(), req.validTo(), blank(req.note()), 0);
    }

    private void require(UUID legalEntityId) {
        if (!allowed(PayrollPermissions.BONUS_RULE_UPDATE, legalEntityId)) {
            throw ApiException.notFound("legal entity", legalEntityId == null ? "tenant" : legalEntityId);
        }
    }

    private boolean allowed(String permission, UUID legalEntityId) {
        return authz.can(permission, legalEntityId == null ? new AuthorizationTarget.Tenant()
                : new AuthorizationTarget.LegalEntity(legalEntityId));
    }

    private static List<String> codes(List<String> values) {
        return values == null ? List.of() : values.stream().filter(v -> v != null && !v.isBlank())
                .map(v -> v.strip().toUpperCase(Locale.ROOT)).distinct().toList();
    }

    private static String upper(String v) {
        return v == null || v.isBlank() ? null : v.strip().toUpperCase(Locale.ROOT);
    }

    private static String blank(String v) {
        return v == null || v.isBlank() ? null : v.strip();
    }
}
