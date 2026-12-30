package vn.yourhrm.payroll.internal.domain.gl;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.Set;
import java.util.TreeMap;
import java.util.UUID;

/**
 * Builds the GL journal of one legal entity from payroll result lines and the GL mappings (BR-PAY-113, US-PAY-101;
 * the export of an approved run, US-PAY-102, calls it with the run's lines). Pure and deterministic.
 *
 * <ul>
 * <li>Each line with an amount posts Dr {@code debitAccount} / Cr {@code creditAccount} of its mapping; a negative
 * amount (refund, retro recovery) posts the other way round. The journal is therefore balanced by construction.</li>
 * <li>Lines of the kinds {@link #MUST_MAP} (pay, deductions, insurance, PIT) without a mapping are exceptions
 * ({@code gl-mapping-missing}, one per component with the number of lines and the amount) and are left out; the
 * journal is not exportable while any exists. INFORMATION and NET lines post only when mapped (e.g. NET_PAY Dr 334 /
 * Cr 112 for the payment).</li>
 * <li>Journal lines are summed per account, side, cost centre, org unit, component and project, in a stable order.
 * The project follows the mapping's cost-centre segment side (BR-PAY-114: allocated lines carry one).</li>
 * </ul>
 */
public final class GlJournalBuilder {

    /** Result-line kinds that must be mapped. */
    public static final Set<String> MUST_MAP = Set.of("EARNING", "ALLOWANCE", "DEDUCTION", "EMPLOYEE_CONTRIBUTION",
            "EMPLOYER_CONTRIBUTION", "TAX");

    private GlJournalBuilder() {
    }

    /**
     * One payroll result line of an employee.
     *
     * @param kind          the result-line kind (EARNING, ALLOWANCE, DEDUCTION, EMPLOYEE_CONTRIBUTION,
     *                      EMPLOYER_CONTRIBUTION, TAX, INFORMATION, NET)
     * @param costCategory  DIRECT, PRODUCTION_OVERHEAD, SELLING, ADMIN or null (ANY)
     * @param costCentreId  the employee's default cost centre, or the allocated one (BR-PAY-114)
     * @param projectCode   the allocated project (BR-PAY-114, Phase 2): the customer's ERP project code (PAY-P2-07),
     *                      null = none
     */
    public record ResultLine(UUID employmentId, String componentCode, String kind, BigDecimal amount,
            String costCategory, UUID costCentreId, UUID orgUnitId, String projectCode) {

        public ResultLine(UUID employmentId, String componentCode, String kind, BigDecimal amount,
                String costCategory, UUID costCentreId, UUID orgUnitId) {
            this(employmentId, componentCode, kind, amount, costCategory, costCentreId, orgUnitId, null);
        }

        /** The same line with another amount, cost centre and project (one share of a cost allocation). */
        public ResultLine allocated(BigDecimal part, UUID costCentre, String project) {
            return new ResultLine(employmentId, componentCode, kind, part, costCategory, costCentre, orgUnitId,
                    project);
        }
    }

    /** One journal line: exactly one of debit / credit is positive. */
    public record JournalLine(int lineNo, String accountCode, BigDecimal debit, BigDecimal credit,
            UUID costCentreId, UUID orgUnitId, String componentCode, String description, String projectCode) {

        public JournalLine(int lineNo, String accountCode, BigDecimal debit, BigDecimal credit, UUID costCentreId,
                UUID orgUnitId, String componentCode, String description) {
            this(lineNo, accountCode, debit, credit, costCentreId, orgUnitId, componentCode, description, null);
        }
    }

    /** A component without a mapping. */
    public record Unmapped(String componentCode, String costCategory, int lines, BigDecimal amount) {
    }

    public record Journal(UUID legalEntityId, LocalDate postingDate, List<JournalLine> lines, BigDecimal totalDebit,
            BigDecimal totalCredit, List<Unmapped> unmapped) {

        public boolean balanced() {
            return totalDebit.compareTo(totalCredit) == 0;
        }

        public boolean exportable() {
            return unmapped.isEmpty() && balanced();
        }
    }

    private record Key(String account, boolean debit, UUID costCentre, UUID orgUnit, String component,
            String project) {
    }

    public static Journal build(UUID legalEntityId, LocalDate postingDate, List<GlMapping> mappings,
            List<ResultLine> lines) {
        return build(legalEntityId, postingDate, mappings, lines, code -> code);
    }

    /** As {@link #build(UUID, LocalDate, List, List)}, the line descriptions given by {@code describe} (code → text). */
    public static Journal build(UUID legalEntityId, LocalDate postingDate, List<GlMapping> mappings,
            List<ResultLine> lines, java.util.function.Function<String, String> describe) {
        Map<Key, BigDecimal> sums = new LinkedHashMap<>();
        Map<String, Unmapped> unmapped = new TreeMap<>();
        for (ResultLine l : lines) {
            if (l.amount() == null || l.amount().signum() == 0) {
                continue;
            }
            GlMapping m = GlMapping.resolve(mappings, l.componentCode(), legalEntityId, l.costCategory(),
                    postingDate).orElse(null);
            if (m == null) {
                if (MUST_MAP.contains(l.kind())) {
                    String cat = l.costCategory() == null ? "ANY" : l.costCategory();
                    unmapped.merge(l.componentCode() + "|" + cat, new Unmapped(l.componentCode(), cat, 1,
                            l.amount()), (a, b) -> new Unmapped(a.componentCode(), a.costCategory(),
                                    a.lines() + 1, a.amount().add(b.amount())));
                }
                continue;
            }
            boolean positive = l.amount().signum() > 0;
            BigDecimal abs = l.amount().abs();
            String dr = positive ? m.debitAccount() : m.creditAccount();
            String cr = positive ? m.creditAccount() : m.debitAccount();
            String drSide = positive ? "DEBIT" : "CREDIT";
            String crSide = positive ? "CREDIT" : "DEBIT";
            sums.merge(new Key(dr, true, seg(m, "cost_centre", drSide, l.costCentreId()),
                    seg(m, "org_unit", drSide, l.orgUnitId()), l.componentCode(),
                    seg(m, "cost_centre", drSide, l.projectCode())), abs, BigDecimal::add);
            sums.merge(new Key(cr, false, seg(m, "cost_centre", crSide, l.costCentreId()),
                    seg(m, "org_unit", crSide, l.orgUnitId()), l.componentCode(),
                    seg(m, "cost_centre", crSide, l.projectCode())), abs, BigDecimal::add);
        }
        List<Map.Entry<Key, BigDecimal>> entries = new ArrayList<>(sums.entrySet());
        entries.sort(Comparator.comparing((Map.Entry<Key, BigDecimal> e) -> e.getKey().debit() ? 0 : 1)
                .thenComparing(e -> e.getKey().account())
                .thenComparing(e -> e.getKey().component())
                .thenComparing(e -> Objects.toString(e.getKey().costCentre(), ""))
                .thenComparing(e -> Objects.toString(e.getKey().orgUnit(), ""))
                .thenComparing(e -> Objects.toString(e.getKey().project(), "")));
        List<JournalLine> out = new ArrayList<>();
        BigDecimal debit = BigDecimal.ZERO;
        BigDecimal credit = BigDecimal.ZERO;
        int no = 0;
        for (Map.Entry<Key, BigDecimal> e : entries) {
            Key k = e.getKey();
            BigDecimal a = e.getValue();
            out.add(new JournalLine(++no, k.account(), k.debit() ? a : BigDecimal.ZERO, k.debit() ? BigDecimal.ZERO
                    : a, k.costCentre(), k.orgUnit(), k.component(), describe.apply(k.component()), k.project()));
            if (k.debit()) {
                debit = debit.add(a);
            } else {
                credit = credit.add(a);
            }
        }
        return new Journal(legalEntityId, postingDate, List.copyOf(out), debit, credit,
                List.copyOf(unmapped.values()));
    }

    private static <T> T seg(GlMapping m, String segment, String side, T value) {
        String rule = m.side(segment);
        return "BOTH".equals(rule) || rule.equals(side) ? value : null;
    }
}
