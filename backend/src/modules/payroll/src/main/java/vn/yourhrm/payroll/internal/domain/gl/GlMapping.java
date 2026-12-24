package vn.yourhrm.payroll.internal.domain.gl;

import java.time.LocalDate;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The GL accounts of one pay component (BR-PAY-113, US-PAY-101): debit and credit account per legal entity (null =
 * every legal entity of the tenant) and cost category, effective-dated, with the segment rules of the journal lines.
 * Accounts follow the legal entity's chart (TT99 / TT200 / TT133 [verify-legal]; TT99/2025 replaces TT200 from fiscal year 2026, PAY-P2-05), e.g. 622/627/641/642 against 334 for pay,
 * 334 against 3383/3384/3386 for employee insurance, 3335 for PIT, 3382 for KPCĐ, 141 for advances.
 *
 * <p>Segment rules: {@code {"cost_centre": "DEBIT"|"CREDIT"|"BOTH"|"NONE", "org_unit": ...}}; default: the
 * employee's (default) cost centre on the debit side, no org unit. Resolution for an employee line: the legal entity's
 * own mapping before the tenant-wide one, the exact cost category before ANY.
 *
 * @param validTo exclusive, null = open
 */
public record GlMapping(UUID id, UUID legalEntityId, UUID componentId, String componentCode, String costCategory,
        String chartOfAccounts, String debitAccount, String creditAccount, Map<String, String> segmentRules,
        LocalDate validFrom, LocalDate validTo) {

    public static final Set<String> CATEGORIES = Set.of("ANY", "DIRECT", "PRODUCTION_OVERHEAD", "SELLING", "ADMIN");
    public static final Set<String> CHARTS = Set.of("TT99", "TT200", "TT133", "OTHER");
    public static final Set<String> SEGMENTS = Set.of("cost_centre", "org_unit");
    public static final Set<String> SIDES = Set.of("DEBIT", "CREDIT", "BOTH", "NONE");
    private static final Pattern ACCOUNT = Pattern.compile("[0-9A-Za-z][0-9A-Za-z._-]{0,29}");

    public GlMapping {
        costCategory = costCategory == null ? "ANY" : costCategory.strip().toUpperCase(Locale.ROOT);
        chartOfAccounts = chartOfAccounts == null ? "TT200" : chartOfAccounts.strip().toUpperCase(Locale.ROOT);
        segmentRules = segmentRules == null ? Map.of() : Map.copyOf(segmentRules);
        debitAccount = debitAccount == null ? null : debitAccount.strip();
        creditAccount = creditAccount == null ? null : creditAccount.strip();
        if (!CATEGORIES.contains(costCategory)) {
            throw invalid("The cost category is one of " + CATEGORIES);
        }
        if (!CHARTS.contains(chartOfAccounts)) {
            throw invalid("The chart of accounts is TT99, TT200, TT133 or OTHER");
        }
        if (debitAccount == null || !ACCOUNT.matcher(debitAccount).matches() || creditAccount == null
                || !ACCOUNT.matcher(creditAccount).matches()) {
            throw invalid("The debit and credit accounts are required (letters, digits, . _ -)");
        }
        if (debitAccount.equals(creditAccount)) {
            throw invalid("The debit and credit accounts must differ");
        }
        if (validFrom == null || (validTo != null && !validTo.isAfter(validFrom))) {
            throw invalid("The mapping needs a start date and must end after it starts");
        }
        for (Map.Entry<String, String> e : segmentRules.entrySet()) {
            if (!SEGMENTS.contains(e.getKey()) || !SIDES.contains(e.getValue())) {
                throw invalid("Segment rules map cost_centre / org_unit to DEBIT, CREDIT, BOTH or NONE");
            }
        }
    }

    public boolean inForce(LocalDate d) {
        return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
    }

    /** Where the segment goes: DEBIT, CREDIT, BOTH or NONE. */
    public String side(String segment) {
        return segmentRules.getOrDefault(segment, "cost_centre".equals(segment) ? "DEBIT" : "NONE");
    }

    /**
     * The mapping of {@code componentCode} for an employee of {@code legalEntityId} in {@code costCategory} on
     * {@code date}: legal entity before tenant-wide, exact category before ANY.
     */
    public static Optional<GlMapping> resolve(List<GlMapping> mappings, String componentCode, UUID legalEntityId,
            String costCategory, LocalDate date) {
        String cat = costCategory == null ? "ANY" : costCategory;
        return mappings.stream()
                .filter(m -> m.componentCode().equals(componentCode) && m.inForce(date)
                        && (m.legalEntityId() == null || m.legalEntityId().equals(legalEntityId))
                        && ("ANY".equals(m.costCategory()) || m.costCategory().equals(cat)))
                .min(Comparator.comparingInt((GlMapping m) -> m.legalEntityId() == null ? 1 : 0)
                        .thenComparingInt(m -> "ANY".equals(m.costCategory()) ? 1 : 0));
    }

    static ApiException invalid(String message) {
        return ApiException.unprocessable("invalid-gl-mapping", message);
    }
}
