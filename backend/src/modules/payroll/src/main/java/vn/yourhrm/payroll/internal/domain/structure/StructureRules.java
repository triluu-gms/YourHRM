package vn.yourhrm.payroll.internal.domain.structure;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Objects;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.regex.Pattern;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Salary structures (cơ cấu lương, BR-PAY-007, US-PAY-014): a set of pay components with default amounts or formula
 * overrides, assigned by criteria (legal entity, Core grade, employee category, worker category, contract type, pay
 * group; each null = any) and effective-dated. When several ACTIVE structures match an employee, the lowest
 * {@code priority} wins, then the most specific (more criteria set), then the code; two structures equal on priority
 * and specificity are reported as ambiguous. Pure rules: no I/O.
 */
public final class StructureRules {

    static final Pattern CODE = Pattern.compile("^[A-Z][A-Z0-9_.-]{1,39}$");
    static final Pattern CRITERION = Pattern.compile("^[A-Z0-9][A-Z0-9_.-]{0,39}$");
    public static final int MAX_LINES = 200;

    private StructureRules() {
    }

    /** The criteria an employee is matched on (all optional). */
    public record Criteria(UUID legalEntityId, UUID gradeId, String employeeCategoryCode, String workerCategoryCode,
            String contractTypeCode, UUID payGroupId) {

        public Criteria {
            employeeCategoryCode = upper(employeeCategoryCode);
            workerCategoryCode = upper(workerCategoryCode);
            contractTypeCode = upper(contractTypeCode);
        }

        int specificity() {
            int n = 0;
            for (Object o : new Object[] {legalEntityId, gradeId, employeeCategoryCode, workerCategoryCode,
                    contractTypeCode, payGroupId}) {
                n += o == null ? 0 : 1;
            }
            return n;
        }
    }

    /** A structure header as checked; {@code validTo} exclusive. */
    public record StructureSpec(String code, String name, Criteria criteria, int priority, LocalDate validFrom,
            LocalDate validTo) {

        public boolean coversDate(LocalDate d) {
            return !d.isBefore(validFrom) && (validTo == null || d.isBefore(validTo));
        }
    }

    /** One line as checked. */
    public record LineSpec(UUID componentId, BigDecimal defaultAmount, UUID formulaId, int calcOrder,
            boolean mandatory) {
    }

    /** A candidate for resolution: an ACTIVE structure. */
    public record Candidate(UUID id, StructureSpec spec) {
    }

    /** The resolution: the winner (null when none matches), every match in rank order, and ambiguity. */
    public record Resolution(Candidate winner, List<Candidate> matches, boolean ambiguous) {
    }

    public static StructureSpec structure(String code, String name, Criteria criteria, Integer priority,
            LocalDate validFrom, LocalDate validTo) {
        String c = upper(code);
        if (c == null || !CODE.matcher(c).matches()) {
            throw invalid("invalid-structure-code", "The structure code is 2-40 upper-case letters, digits, '_', '.'"
                    + " or '-', starting with a letter (e.g. VP_HN, NHA_MAY)");
        }
        String n = name == null || name.isBlank() ? null : name.strip();
        if (n == null || n.length() > 200) {
            throw invalid("invalid-name", "The name is required, at most 200 characters");
        }
        Criteria cr = criteria == null ? new Criteria(null, null, null, null, null, null) : criteria;
        for (String v : new String[] {cr.employeeCategoryCode(), cr.workerCategoryCode(), cr.contractTypeCode()}) {
            if (v != null && !CRITERION.matcher(v).matches()) {
                throw invalid("invalid-criterion", "Category and contract type codes are upper-case letters, digits,"
                        + " '_', '.' or '-'");
            }
        }
        int p = priority == null ? 100 : priority;
        if (p < 0 || p > 9999) {
            throw invalid("invalid-priority", "The priority is 0-9999 (lower is evaluated first)");
        }
        if (validFrom == null) {
            throw invalid("valid-from-required", "The start date is required");
        }
        if (validTo != null && !validTo.isAfter(validFrom)) {
            throw invalid("invalid-period", "The end date (exclusive) is after the start date");
        }
        return new StructureSpec(c, n, cr, p, validFrom, validTo);
    }

    /** The lines of a structure: each component once, amounts non-negative with at most 4 decimals. */
    public static List<LineSpec> lines(List<LineSpec> raw) {
        List<LineSpec> in = raw == null ? List.of() : raw;
        if (in.size() > MAX_LINES) {
            throw invalid("too-many-lines", "A structure has at most " + MAX_LINES + " lines");
        }
        Set<UUID> seen = new HashSet<>();
        List<LineSpec> out = new ArrayList<>(in.size());
        for (LineSpec l : in) {
            if (l.componentId() == null) {
                throw invalid("component-required", "Every line names a pay component");
            }
            if (!seen.add(l.componentId())) {
                throw invalid("duplicate-line", "Component " + l.componentId() + " appears twice");
            }
            BigDecimal a = l.defaultAmount();
            if (a != null && (a.signum() < 0 || a.stripTrailingZeros().scale() > 4 || a.precision() - a.scale() > 15)) {
                throw invalid("invalid-amount", "A default amount is non-negative with at most 4 decimals");
            }
            if (a != null && l.formulaId() != null) {
                throw invalid("amount-or-formula", "A line has a default amount or a formula override, not both");
            }
            out.add(l);
        }
        out.sort(Comparator.comparingInt(LineSpec::calcOrder));
        return out;
    }

    /** Does the structure apply to an employee with {@code who}? A null structure criterion matches anything. */
    public static boolean matches(StructureSpec s, Criteria who) {
        Criteria c = s.criteria();
        return same(c.legalEntityId(), who.legalEntityId()) && same(c.gradeId(), who.gradeId())
                && same(c.employeeCategoryCode(), who.employeeCategoryCode())
                && same(c.workerCategoryCode(), who.workerCategoryCode())
                && same(c.contractTypeCode(), who.contractTypeCode()) && same(c.payGroupId(), who.payGroupId());
    }

    /** Resolves among ACTIVE candidates on {@code asOf}. */
    public static Resolution resolve(List<Candidate> active, Criteria who, LocalDate asOf) {
        Comparator<Candidate> rank = Comparator.<Candidate>comparingInt(c -> c.spec().priority())
                .thenComparing(c -> -c.spec().criteria().specificity())
                .thenComparing(c -> c.spec().code());
        List<Candidate> matches = active.stream().filter(c -> c.spec().coversDate(asOf))
                .filter(c -> matches(c.spec(), who)).sorted(rank).toList();
        if (matches.isEmpty()) {
            return new Resolution(null, matches, false);
        }
        boolean ambiguous = matches.size() > 1
                && matches.get(0).spec().priority() == matches.get(1).spec().priority()
                && matches.get(0).spec().criteria().specificity() == matches.get(1).spec().criteria().specificity();
        return new Resolution(matches.getFirst(), matches, ambiguous);
    }

    /**
     * Decision P6-01: the first ACTIVE structure (other than {@code self}) with the same priority as {@code s} that can
     * apply to the same employee on the same day: overlapping validity and, for every criterion, equal values or a
     * null (any) on either side. Activating {@code s}, or changing an active one into such a tie, is refused, so the
     * resolution never needs a tie-break.
     */
    public static Optional<Candidate> priorityConflict(UUID self, StructureSpec s, List<Candidate> active) {
        return active.stream()
                .filter(c -> !c.id().equals(self) && c.spec().priority() == s.priority())
                .filter(c -> overlaps(c.spec(), s) && canCoApply(c.spec().criteria(), s.criteria()))
                .min(Comparator.comparing(c -> c.spec().code()));
    }

    static boolean overlaps(StructureSpec a, StructureSpec b) {
        return (a.validTo() == null || b.validFrom().isBefore(a.validTo()))
                && (b.validTo() == null || a.validFrom().isBefore(b.validTo()));
    }

    static boolean canCoApply(Criteria a, Criteria b) {
        Criteria x = a == null ? new Criteria(null, null, null, null, null, null) : a;
        Criteria y = b == null ? new Criteria(null, null, null, null, null, null) : b;
        return either(x.legalEntityId(), y.legalEntityId()) && either(x.gradeId(), y.gradeId())
                && either(x.employeeCategoryCode(), y.employeeCategoryCode())
                && either(x.workerCategoryCode(), y.workerCategoryCode())
                && either(x.contractTypeCode(), y.contractTypeCode()) && either(x.payGroupId(), y.payGroupId());
    }

    private static boolean either(Object a, Object b) {
        return a == null || b == null || a.equals(b);
    }

    private static boolean same(Object structure, Object employee) {
        return structure == null || Objects.equals(structure, employee);
    }

    static String upper(String s) {
        return s == null || s.isBlank() ? null : s.strip().toUpperCase(Locale.ROOT);
    }

    private static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
