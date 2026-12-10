package vn.yourhrm.people.internal.application.contract;

import com.fasterxml.jackson.annotation.JsonInclude;
import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import vn.yourhrm.people.internal.domain.contract.ContractType;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The terms written in a labour contract (BR-PPL-057; Labour Code 2019 art. 21 [verify-legal]), stored as the jsonb
 * {@code hr.contract.terms}: editable while the contract is a draft, completed from master data and frozen at signing
 * ({@code terms_snapshot_at}). The employee's national id (CCCD) is deliberately not part of it (P3 minimisation, review
 * Q2): the document generator reads it from {@code hr.person} for holders of the sensitive view only.
 *
 * <p>Pay terms ({@code payBasis}, {@code salaryAmount}, allowance amounts) are P2: they need
 * {@code hr.compensation.update} to set and {@code hr.compensation.view} to read (masked otherwise). They are what the
 * contract says; the salary record stays the single source of agreed pay for Payroll (BR-PPL-040). When no pay term
 * is entered, signing copies the salary record in force on the contract start.
 *
 * @param workplace       địa điểm làm việc; at signing defaults to the primary assignment's location name
 * @param workingTime     thời giờ làm việc, thời giờ nghỉ ngơi (free text: the schedule itself belongs to T&A)
 * @param payBasis        GROSS | NET
 * @param salaryAmount    mức lương theo công việc hoặc chức danh, per month unless the text says otherwise
 * @param currencyCode    VND by default (R2-09)
 * @param paymentMethod   hình thức trả lương (e.g. bank transfer)
 * @param paymentTiming   kỳ hạn trả lương (e.g. "by the 5th of the next month")
 * @param allowances      phụ cấp lương và các khoản bổ sung khác
 * @param socialInsurance the compulsory SI / HI / UI clause (free text; contributions are Payroll's)
 * @param employeeAddress nơi cư trú of the employee; at signing defaults to the PERMANENT (else CURRENT) address
 * @param defaulted       keys completed from master data at signing (evidence of where the value came from)
 */
@JsonInclude(JsonInclude.Include.NON_NULL)
public record LabourTerms(String workplace, String workingTime, String payBasis, BigDecimal salaryAmount,
        String currencyCode, String paymentMethod, String paymentTiming, List<Allowance> allowances,
        String socialInsurance, String employeeAddress, List<String> defaulted) {

    /** One allowance; {@code amount} null = described in words only (e.g. "theo quy chế"). */
    @JsonInclude(JsonInclude.Include.NON_NULL)
    public record Allowance(String name, BigDecimal amount) {
    }

    public static final LabourTerms EMPTY = new LabourTerms(null, null, null, null, null, null, null, null, null, null,
            null);

    static final Set<String> PAY_BASES = Set.of("GROSS", "NET");
    static final int MAX_ALLOWANCES = 30;

    /** Terms art. 21 requires in every labour contract that this record carries [verify-legal]. */
    static final List<String> MANDATORY = List.of("workplace", "workingTime", "salaryAmount", "socialInsurance",
            "employeeAddress");

    public LabourTerms {
        allowances = allowances == null ? null : List.copyOf(allowances);
        defaulted = defaulted == null || defaulted.isEmpty() ? null : List.copyOf(defaulted);
        workplace = blank(workplace);
        workingTime = blank(workingTime);
        payBasis = blank(payBasis);
        currencyCode = blank(currencyCode);
        paymentMethod = blank(paymentMethod);
        paymentTiming = blank(paymentTiming);
        socialInsurance = blank(socialInsurance);
        employeeAddress = blank(employeeAddress);
    }

    /**
     * Whether the art. 21 mandatory list is checked for a contract type: the labour contracts and the probation
     * agreement (art. 24.1 lists a subset of art. 21) [verify-legal]; not apprenticeship, internship or service
     * agreements.
     */
    public static boolean appliesTo(String contractTypeCode) {
        return ContractType.of(contractTypeCode).map(t -> t.labourContract() || t == ContractType.PROBATION)
                .orElse(false);
    }

    public static LabourTerms orEmpty(LabourTerms t) {
        return t == null ? EMPTY : t;
    }

    /** Checks the content (the DB only checks the shape); returns the terms with the default currency. */
    LabourTerms validated() {
        if (payBasis != null && !PAY_BASES.contains(payBasis)) {
            throw ApiException.unprocessable("invalid-pay-basis", "Unknown pay basis " + payBasis,
                    Map.of("allowed", List.copyOf(PAY_BASES)));
        }
        if (salaryAmount != null && salaryAmount.signum() < 0) {
            throw ApiException.unprocessable("invalid-salary-amount", "The salary in the contract cannot be negative");
        }
        if (allowances != null) {
            if (allowances.size() > MAX_ALLOWANCES) {
                throw ApiException.unprocessable("too-many-allowances", "At most " + MAX_ALLOWANCES + " allowances");
            }
            for (Allowance a : allowances) {
                if (a == null || a.name() == null || a.name().isBlank()) {
                    throw ApiException.unprocessable("allowance-name-required", "Every allowance needs a name");
                }
                if (a.amount() != null && a.amount().signum() < 0) {
                    throw ApiException.unprocessable("invalid-allowance-amount", "An allowance cannot be negative");
                }
            }
        }
        String currency = currencyCode == null && (salaryAmount != null || hasAllowanceAmounts()) ? "VND" : currencyCode;
        return new LabourTerms(workplace, workingTime, payBasis, salaryAmount, currency, paymentMethod, paymentTiming,
                allowances == null || allowances.isEmpty() ? null : allowances, socialInsurance, employeeAddress,
                defaulted);
    }

    private boolean hasAllowanceAmounts() {
        return allowances != null && allowances.stream().anyMatch(a -> a != null && a.amount() != null);
    }

    /** True when any P2 pay term is set. */
    public boolean hasPay() {
        return payBasis != null || salaryAmount != null || hasAllowanceAmounts();
    }

    /** The pay terms only (for comparing whether a change touches pay). */
    Object payPart() {
        return List.of(Objects.toString(payBasis, ""), salaryAmount == null ? "" : salaryAmount.stripTrailingZeros()
                        .toPlainString(), Objects.toString(currencyCode, ""),
                allowances == null ? List.of() : allowances.stream()
                        .map(a -> a.name() + "=" + (a.amount() == null ? "" : a.amount().stripTrailingZeros().toPlainString()))
                        .toList());
    }

    /** These terms with the pay terms of {@code other} (keeps pay a user without the compensation view cannot see). */
    LabourTerms withPayOf(LabourTerms other) {
        LabourTerms o = orEmpty(other);
        List<Allowance> merged = o.allowances;
        if (o.allowances == null && allowances != null) {
            merged = allowances.stream().map(a -> new Allowance(a.name(), null)).toList();
        }
        return new LabourTerms(workplace, workingTime, o.payBasis, o.salaryAmount, o.currencyCode, paymentMethod,
                paymentTiming, merged, socialInsurance, employeeAddress, defaulted);
    }

    /** The terms with the pay amounts hidden (users without {@code hr.compensation.view}). */
    public LabourTerms withoutPay() {
        return new LabourTerms(workplace, workingTime, null, null, null, paymentMethod, paymentTiming,
                allowances == null ? null : allowances.stream().map(a -> new Allowance(a.name(), null)).toList(),
                socialInsurance, employeeAddress, defaulted);
    }

    LabourTerms withDefaults(String defaultWorkplace, String defaultAddress, String salaryBasis, BigDecimal salary,
            String salaryCurrency, List<Allowance> salaryAllowances) {
        List<String> filled = new ArrayList<>(defaulted == null ? List.of() : defaulted);
        String wp = workplace;
        if (wp == null && defaultWorkplace != null) {
            wp = defaultWorkplace;
            filled.add("workplace");
        }
        String addr = employeeAddress;
        if (addr == null && defaultAddress != null) {
            addr = defaultAddress;
            filled.add("employeeAddress");
        }
        String basis = payBasis;
        BigDecimal amount = salaryAmount;
        String currency = currencyCode;
        List<Allowance> alw = allowances;
        if (!hasPay() && salary != null) {
            basis = salaryBasis;
            amount = salary;
            currency = salaryCurrency;
            filled.add("salaryAmount");
            if (alw == null && salaryAllowances != null && !salaryAllowances.isEmpty()) {
                alw = salaryAllowances;
                filled.add("allowances");
            }
        }
        return new LabourTerms(wp, workingTime, basis, amount, currency, paymentMethod, paymentTiming, alw,
                socialInsurance, addr, filled);
    }

    /** Mandatory art. 21 terms still missing [verify-legal]. */
    public List<String> missing() {
        List<String> out = new ArrayList<>();
        if (workplace == null) {
            out.add("workplace");
        }
        if (workingTime == null) {
            out.add("workingTime");
        }
        if (salaryAmount == null) {
            out.add("salaryAmount");
        }
        if (socialInsurance == null) {
            out.add("socialInsurance");
        }
        if (employeeAddress == null) {
            out.add("employeeAddress");
        }
        return out;
    }

    public boolean nothingEntered() {
        return equals(EMPTY);
    }

    private static String blank(String s) {
        return s == null || s.isBlank() ? null : s.trim();
    }
}
