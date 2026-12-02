package vn.yourhrm.payroll.internal.domain.formula;

import java.math.BigDecimal;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import vn.yourhrm.shared.expression.ReferenceCatalog;
import vn.yourhrm.shared.expression.YflType;

/**
 * The tenant's references as of a date, for checking a formula when it is saved (US-PAY-003: an unknown code is
 * refused at save). Built by the application from the database, T&amp;A and the Legal Parameter Service; pure here.
 *
 * @param components     codes of the tenant's pay components (ELEMENT, INPUT, and their own YTD)
 * @param tables         keyed lookup tables and pay scales by code: key types and value type (LOOKUP, P6-03)
 * @param bandTables     codes of band tables (BRACKET)
 * @param attendance     the categories T&amp;A can produce (ATT)
 * @param params         a legal parameter's value on the date, or empty when the pack does not define it
 */
public record PayrollCatalog(Set<String> components, Map<String, Table> tables, Set<String> bandTables,
        Set<String> attendance, Function<String, Optional<Object>> params) implements ReferenceCatalog {

    /** A keyed table as LOOKUP sees it. */
    public record Table(List<YflType> keyTypes, YflType valueType) {
    }

    public PayrollCatalog {
        components = Set.copyOf(components);
        tables = Map.copyOf(tables);
        bandTables = Set.copyOf(bandTables);
        attendance = Set.copyOf(attendance);
    }

    @Override
    public Optional<YflType> lookup(String kind, String code) {
        return switch (kind) {
            case PayrollFunctions.ELEMENT, PayrollFunctions.INPUT ->
                    components.contains(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
            case PayrollFunctions.PARAM -> params.apply(code).flatMap(PayrollCatalog::paramType);
            case PayrollFunctions.ATT -> attendance.contains(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
            case PayrollFunctions.EMP -> EmployeeAttribute.byCode(code).map(EmployeeAttribute::type);
            case PayrollFunctions.YTD -> YtdCodes.TOTALS.contains(code) || components.contains(code)
                    ? Optional.of(YflType.DECIMAL) : Optional.empty();
            case PayrollFunctions.TABLE -> Optional.ofNullable(tables.get(code)).map(Table::valueType);
            case PayrollFunctions.BANDS -> bandTables.contains(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
            default -> Optional.empty();
        };
    }

    @Override
    public List<YflType> parameters(String kind, String code) {
        return PayrollFunctions.TABLE.equals(kind) && tables.containsKey(code) ? tables.get(code).keyTypes()
                : List.of();
    }

    /** A number, text or boolean parameter is usable in a formula; lists and maps are not. */
    public static Optional<YflType> paramType(Object value) {
        return switch (normalise(value)) {
            case BigDecimal d -> Optional.of(YflType.DECIMAL);
            case Boolean b -> Optional.of(YflType.BOOLEAN);
            case String s -> Optional.of(YflType.TEXT);
            default -> Optional.empty();
        };
    }

    /**
     * A legal parameter value as a formula sees it, at save and at run time alike: any number (or text that is a
     * number) is an exact {@link BigDecimal}, text and booleans stay as they are.
     */
    public static Object normalise(Object value) {
        if (value instanceof BigDecimal) {
            return value;
        }
        if (value instanceof Number n) {
            return new BigDecimal(n.toString());
        }
        if (value instanceof String s) {
            try {
                return new BigDecimal(s.strip());
            } catch (NumberFormatException e) {
                return s;
            }
        }
        return value;
    }
}
