package vn.yourhrm.payroll.internal.domain.formula;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Optional;

/**
 * What a payroll formula may read while it is evaluated for one employment, period and segment (BR-PAY-005,
 * US-PAY-003). The run kernel implements it over the frozen run snapshot (BR-PAY-072, ADR-0009); tests implement it in
 * memory. The engine never sees anything else: no store, no tenant switch, no object graph (sandbox, US-PAY-006).
 *
 * <p>"Missing" is decided here and documented per method, never guessed by the formula: the T&amp;A quantity, variable
 * input and YTD of nothing are 0 (decision P9-03); a missing legal parameter, required employee attribute or lookup
 * key is a calculation error.
 */
public interface FormulaContext {

    /**
     * The value of another component for the same employment and segment, already evaluated (DAG order, US-PAY-005);
     * 0 when the component is not in the employee's resolved structure (it is simply not paid).
     */
    BigDecimal element(String componentCode);

    /**
     * The legal parameter {@code key} as of the segment start, frozen in the run snapshot (LPS, ADR-0010): a
     * {@link BigDecimal}, {@link String} or {@link Boolean}. Empty when the pack does not define it.
     */
    Optional<Object> param(String key);

    /** The Attendance Result quantity of {@code category} for the segment; 0 when T&amp;A sent no line (P9-03). */
    BigDecimal attendance(String category);

    /** The variable input of component {@code componentCode} for the segment (amount, or qty x rate); 0 when none. */
    BigDecimal input(String componentCode);

    /** An employee attribute ({@link EmployeeAttribute}); empty when it is not set. */
    Optional<Object> employee(EmployeeAttribute attribute);

    /** The YTD balance {@code code} of the tax year for the months before the period; 0 when none. */
    BigDecimal ytd(String code);

    /**
     * The value of a keyed lookup table (or pay scale, decision P6-03) effective on the segment start, for keys in
     * canonical form ({@link LookupKeys#canonical}). Empty when the table has no row for the keys.
     */
    Optional<Object> lookup(String table, List<String> keys);

    /** The bands of a band table effective on the segment start, ordered by {@link Band#from()}. */
    List<Band> bands(String table);

    /**
     * {@code amount} prorated by the proration settings of the component being evaluated (its version's
     * {@code is_prorated}, {@code proration_basis}, {@code non_prorated_rule}) for the segment; {@code amount} when the
     * component is not prorated.
     */
    BigDecimal prorate(BigDecimal amount);

    /** Standard days of the period by the pay group's method (BR-PAY-009). */
    BigDecimal stdDays();

    /** Standard hours of the period. */
    BigDecimal stdHours();

    /** Calendar days of the segment. */
    BigDecimal segmentDays();

    LocalDate periodStart();

    LocalDate periodEnd();

    LocalDate segmentStart();

    LocalDate segmentEnd();
}
