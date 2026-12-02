package vn.yourhrm.payroll.internal.domain.calc;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.function.BiFunction;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.ComponentDef;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.VariableInput;
import vn.yourhrm.payroll.internal.domain.calc.Segmenter.Slice;
import vn.yourhrm.payroll.internal.domain.formula.Band;
import vn.yourhrm.payroll.internal.domain.formula.EmployeeAttribute;
import vn.yourhrm.payroll.internal.domain.formula.FormulaContext;

/**
 * What a formula reads while the kernel evaluates one component in one segment (US-PAY-003): the components already
 * computed in the segment (kernel earnings first, then DAG order), legal parameters and lookups as of the segment
 * start, the segment's Attendance Result quantities and variable inputs, and the employee attributes with the
 * segment's agreed salary. Year-to-date balances are 0 until the run stories keep them.
 */
final class SegmentContext implements FormulaContext {

    private final CalcInput in;
    private final Slice slice;
    private final ComponentDef component;
    private final Map<String, BigDecimal> elements;
    private final List<VariableInput> inputs;
    private final BiFunction<ComponentDef, BigDecimal, BigDecimal> prorator;

    SegmentContext(CalcInput in, Slice slice, ComponentDef component, Map<String, BigDecimal> elements,
            List<VariableInput> inputs, BiFunction<ComponentDef, BigDecimal, BigDecimal> prorator) {
        this.in = in;
        this.slice = slice;
        this.component = component;
        this.elements = elements;
        this.inputs = inputs;
        this.prorator = prorator;
    }

    @Override
    public BigDecimal element(String componentCode) {
        return elements.getOrDefault(componentCode, BigDecimal.ZERO);
    }

    @Override
    public Optional<Object> param(String key) {
        return in.legal().value(key, slice.from());
    }

    @Override
    public BigDecimal attendance(String category) {
        return slice.attendance().getOrDefault(category, BigDecimal.ZERO);
    }

    @Override
    public BigDecimal input(String componentCode) {
        return inputs.stream().filter(v -> v.componentCode().equals(componentCode)).map(VariableInput::amount)
                .reduce(BigDecimal.ZERO, BigDecimal::add);
    }

    @Override
    public Optional<Object> employee(EmployeeAttribute attribute) {
        if (attribute == EmployeeAttribute.AGREED_SALARY && slice.salary() != null) {
            return Optional.of(slice.salary().base());
        }
        if (attribute == EmployeeAttribute.PAY_BASIS && slice.salary() != null) {
            return Optional.of(slice.salary().payBasis());
        }
        Map<EmployeeAttribute, Object> attrs = new HashMap<>(in.employee().attributes());
        return Optional.ofNullable(attrs.get(attribute));
    }

    @Override
    public BigDecimal ytd(String code) {
        return BigDecimal.ZERO;
    }

    @Override
    public Optional<Object> lookup(String table, List<String> keys) {
        return in.lookups().lookup(table, keys, slice.from());
    }

    @Override
    public List<Band> bands(String table) {
        return in.lookups().bands(table, slice.from());
    }

    @Override
    public BigDecimal prorate(BigDecimal amount) {
        return prorator.apply(component, amount);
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
        return BigDecimal.valueOf(slice.calendarDays());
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
        return slice.from();
    }

    @Override
    public LocalDate segmentEnd() {
        return slice.to();
    }
}
