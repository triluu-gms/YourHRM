package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;
import vn.yourhrm.payroll.internal.domain.formula.FormulaContext;

/**
 * The formula context of the formula trial (BR-PAY-006): one employment, one whole pay period, read from the
 * assembled kernel input and the kernel result of the trial, and it <b>records every value the formula reads</b>
 * (the intermediate values shown in the IDE). Components are the period totals of their result lines; legal
 * parameters, lookups and the agreed salary are as of the period start; attendance and variable inputs are the period
 * sums. A multi-segment period is therefore shown as one segment: the kernel lines show the per-segment amounts.
 * Not used by runs; it never changes a result.
 */
public final class FormulaTrialContext implements FormulaContext {

    /** One value the formula read: {@code kind} ELEMENT, PARAM, ATTENDANCE, INPUT, EMPLOYEE, YTD, LOOKUP, BANDS. */
    public record Read(String kind, String code, Object value) {
    }

    private final CalcInput in;
    private final Map<String, BigDecimal> elements;
    private final Map<String, Read> reads = new LinkedHashMap<>();

    public FormulaTrialContext(CalcInput in, CalcResult result) {
        this.in = in;
        this.elements = new LinkedHashMap<>();
        for (CalcResult.Line l : result.lines()) {
            if (l.amount() != null) {
                elements.merge(l.code(), l.amount(), BigDecimal::add);
            }
        }
    }

    /** The values read, in first-read order, one per kind and code. */
    public List<Read> reads() {
        return new ArrayList<>(reads.values());
    }

    private <T> T record(String kind, String code, T value) {
        reads.putIfAbsent(kind + ":" + code, new Read(kind, code, value instanceof Optional<?> o ? o.orElse(null)
                : value));
        return value;
    }

    @Override
    public BigDecimal element(String componentCode) {
        return record("ELEMENT", componentCode, elements.getOrDefault(componentCode, BigDecimal.ZERO));
    }

    @Override
    public Optional<Object> param(String key) {
        return record("PARAM", key, in.legal().value(key, in.period().start()));
    }

    @Override
    public BigDecimal attendance(String category) {
        return record("ATTENDANCE", category, in.attendance().stream().filter(a -> a.category().equals(category))
                .map(CalcInput.AttendanceLine::quantity).reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Override
    public BigDecimal input(String componentCode) {
        return record("INPUT", componentCode, in.inputs().stream()
                .filter(v -> v.componentCode().equals(componentCode)).map(CalcInput.VariableInput::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add));
    }

    @Override
    public Optional<Object> employee(EmployeeAttribute attribute) {
        Object v = in.employee().attributes().get(attribute);
        if (v == null && !in.salaries().isEmpty()) {
            CalcInput.SalaryTerms s = in.salaries().getFirst();
            if (attribute == EmployeeAttribute.AGREED_SALARY) {
                v = s.base();
            } else if (attribute == EmployeeAttribute.PAY_BASIS) {
                v = s.payBasis();
            }
        }
        return record("EMPLOYEE", attribute.name(), Optional.ofNullable(v));
    }

    @Override
    public BigDecimal ytd(String code) {
        return record("YTD", code, BigDecimal.ZERO);
    }

    @Override
    public Optional<Object> lookup(String table, List<String> keys) {
        return record("LOOKUP", table + String.valueOf(keys), in.lookups().lookup(table, keys, in.period().start()));
    }

    @Override
    public List<Band> bands(String table) {
        List<Band> b = in.lookups().bands(table, in.period().start());
        record("BANDS", table, b.size());
        return b;
    }

    @Override
    public BigDecimal prorate(BigDecimal amount) {
        return amount;
    }

    @Override
    public BigDecimal stdDays() {
        return in.period().stdDays();
    }

    @Override
    public BigDecimal stdHours() {
        return in.period().stdHours();
    }

    @Override
    public BigDecimal segmentDays() {
        return BigDecimal.valueOf(ChronoUnit.DAYS.between(in.period().start(), in.period().end()) + 1);
    }

    @Override
    public LocalDate periodStart() {
        return in.period().start();
    }

    @Override
    public LocalDate periodEnd() {
        return in.period().end();
    }

    @Override
    public LocalDate segmentStart() {
        return in.period().start();
    }

    @Override
    public LocalDate segmentEnd() {
        return in.period().end();
    }
}
