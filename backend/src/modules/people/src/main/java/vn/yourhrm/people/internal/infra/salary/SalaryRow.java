package vn.yourhrm.people.internal.infra.salary;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import vn.yourhrm.people.api.SalaryEvents.Allowance;

/**
 * One version of {@code hr.salary_record} (bi-temporal) with its contractual allowances. Amounts are P2.
 * {@code autoOrigin} / {@code originContractId}: set when People wrote the version itself from the probation of that
 * contract (PROBATION_PAY, PROBATION_END; BR-PPL-051), null for versions requested by a user or imported.
 */
public record SalaryRow(UUID id, UUID employmentId, String payBasis, String salaryKind, BigDecimal baseSalaryAmount,
        BigDecimal agreedNetAmount, List<String> netGuaranteedScope, BigDecimal siSalaryAmount, String currencyCode,
        String payScaleCode, String payScaleStepCode, BigDecimal probationPct, String actionCode, String reasonCode,
        UUID decisionId, UUID contractAppendixId, LocalDate validFrom, LocalDate validTo, String source,
        Instant recordedAt, Instant supersededAt, UUID supersededBy, String correctionReason,
        List<Allowance> allowances, String autoOrigin, UUID originContractId) {

    public SalaryRow {
        allowances = allowances == null ? List.of() : List.copyOf(allowances);
    }

    /** A version written by a user request or an import (no automatic origin). */
    public SalaryRow(UUID id, UUID employmentId, String payBasis, String salaryKind, BigDecimal baseSalaryAmount,
            BigDecimal agreedNetAmount, List<String> netGuaranteedScope, BigDecimal siSalaryAmount,
            String currencyCode, String payScaleCode, String payScaleStepCode, BigDecimal probationPct,
            String actionCode, String reasonCode, UUID decisionId, UUID contractAppendixId, LocalDate validFrom,
            LocalDate validTo, String source, Instant recordedAt, Instant supersededAt, UUID supersededBy,
            String correctionReason, List<Allowance> allowances) {
        this(id, employmentId, payBasis, salaryKind, baseSalaryAmount, agreedNetAmount, netGuaranteedScope,
                siSalaryAmount, currencyCode, payScaleCode, payScaleStepCode, probationPct, actionCode, reasonCode,
                decisionId, contractAppendixId, validFrom, validTo, source, recordedAt, supersededAt, supersededBy,
                correctionReason, allowances, null, null);
    }

    public SalaryRow withId(UUID newId) {
        return new SalaryRow(newId, employmentId, payBasis, salaryKind, baseSalaryAmount, agreedNetAmount,
                netGuaranteedScope, siSalaryAmount, currencyCode, payScaleCode, payScaleStepCode, probationPct,
                actionCode, reasonCode, decisionId, contractAppendixId, validFrom, validTo, source, null, null, null,
                correctionReason, allowances, autoOrigin, originContractId);
    }

    public SalaryRow withPeriod(LocalDate from, LocalDate to) {
        return new SalaryRow(id, employmentId, payBasis, salaryKind, baseSalaryAmount, agreedNetAmount,
                netGuaranteedScope, siSalaryAmount, currencyCode, payScaleCode, payScaleStepCode, probationPct,
                actionCode, reasonCode, decisionId, contractAppendixId, from, to, source, recordedAt, supersededAt,
                supersededBy, correctionReason, allowances, autoOrigin, originContractId);
    }

    public SalaryRow withDocuments(UUID decision, UUID appendix) {
        return new SalaryRow(id, employmentId, payBasis, salaryKind, baseSalaryAmount, agreedNetAmount,
                netGuaranteedScope, siSalaryAmount, currencyCode, payScaleCode, payScaleStepCode, probationPct,
                actionCode, reasonCode, decision, appendix, validFrom, validTo, source, recordedAt, supersededAt,
                supersededBy, correctionReason, allowances, autoOrigin, originContractId);
    }

    public SalaryRow withCorrectionReason(String reason) {
        return new SalaryRow(id, employmentId, payBasis, salaryKind, baseSalaryAmount, agreedNetAmount,
                netGuaranteedScope, siSalaryAmount, currencyCode, payScaleCode, payScaleStepCode, probationPct,
                actionCode, reasonCode, decisionId, contractAppendixId, validFrom, validTo, source, recordedAt,
                supersededAt, supersededBy, reason, allowances, autoOrigin, originContractId);
    }

    /**
     * A new version (fresh id, not yet recorded) with probation % {@code pct} written by People from the probation of
     * {@code contractId} ({@code origin} PROBATION_PAY / PROBATION_END), action / reason / documents as given.
     */
    public SalaryRow withProbation(UUID newId, BigDecimal pct, String origin, UUID contractId, String action,
            String reason, UUID decision, UUID appendix, String correction) {
        return new SalaryRow(newId, employmentId, payBasis, salaryKind, baseSalaryAmount, agreedNetAmount,
                netGuaranteedScope, siSalaryAmount, currencyCode, payScaleCode, payScaleStepCode, pct, action, reason,
                decision, appendix, validFrom, validTo, "APP", null, null, null, correction, allowances, origin,
                contractId);
    }

    public boolean covers(LocalDate d) {
        return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
    }
}
