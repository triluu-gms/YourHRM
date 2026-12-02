package vn.yourhrm.payroll.internal.domain.formula;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.LinkedHashSet;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import vn.yourhrm.shared.expression.ReferenceCatalog;
import vn.yourhrm.shared.expression.YflType;

/**
 * An in-memory {@link FormulaContext} and the matching {@link ReferenceCatalog}, for unit tests and the golden
 * scenarios ({@code src/test/resources/yfl-golden}). Built with the fluent setters below or from YAML
 * ({@link YflGoldenTest}).
 */
final class MapFormulaContext implements FormulaContext {

    /** A keyed lookup table: key types, value type and rows (canonical keys joined with "|"). */
    record Table(List<YflType> keyTypes, YflType valueType, Map<String, Object> rows) {
    }

    final Map<String, BigDecimal> elements = new LinkedHashMap<>();
    final Set<String> components = new LinkedHashSet<>();
    final Map<String, Object> params = new LinkedHashMap<>();
    /** Parameters the catalog knows (the pack defines them) without a value on the calculation date. */
    final Map<String, YflType> paramTypes = new LinkedHashMap<>();
    final Map<String, BigDecimal> attendance = new LinkedHashMap<>();
    final Set<String> attendanceCategories = new LinkedHashSet<>();
    final Map<String, BigDecimal> inputs = new LinkedHashMap<>();
    final Map<EmployeeAttribute, Object> employee = new HashMap<>();
    final Map<String, BigDecimal> ytd = new LinkedHashMap<>();
    final Map<String, Table> tables = new LinkedHashMap<>();
    final Map<String, List<Band>> bands = new LinkedHashMap<>();
    BigDecimal prorationFactor = BigDecimal.ONE;
    BigDecimal stdDays = new BigDecimal("26");
    BigDecimal stdHours = new BigDecimal("208");
    LocalDate periodStart = LocalDate.of(2027, 1, 1);
    LocalDate periodEnd = LocalDate.of(2027, 1, 31);
    LocalDate segmentStart;
    LocalDate segmentEnd;

    MapFormulaContext element(String code, String value) {
        elements.put(code, new BigDecimal(value));
        components.add(code);
        return this;
    }

    MapFormulaContext component(String code) {
        components.add(code);
        return this;
    }

    MapFormulaContext param(String key, Object value) {
        params.put(key, value instanceof String s && s.matches("-?\\d+(\\.\\d+)?") ? new BigDecimal(s) : value);
        return this;
    }

    MapFormulaContext att(String category, String qty) {
        attendance.put(category, new BigDecimal(qty));
        attendanceCategories.add(category);
        return this;
    }

    MapFormulaContext attCategory(String category) {
        attendanceCategories.add(category);
        return this;
    }

    MapFormulaContext input(String component, String amount) {
        inputs.put(component, new BigDecimal(amount));
        components.add(component);
        return this;
    }

    MapFormulaContext emp(EmployeeAttribute attribute, Object value) {
        employee.put(attribute, value);
        return this;
    }

    MapFormulaContext ytd(String code, String amount) {
        ytd.put(code, new BigDecimal(amount));
        return this;
    }

    MapFormulaContext table(String code, List<YflType> keyTypes, YflType valueType, Map<String, Object> rows) {
        tables.put(code, new Table(keyTypes, valueType, rows));
        return this;
    }

    MapFormulaContext bands(String code, List<Band> list) {
        bands.put(code, list);
        return this;
    }

    /** The catalog of everything this context knows (what a save-time check would find in the database). */
    ReferenceCatalog catalog() {
        return new ReferenceCatalog() {
            @Override
            public Optional<YflType> lookup(String kind, String code) {
                return switch (kind) {
                    case PayrollFunctions.ELEMENT, PayrollFunctions.INPUT ->
                            components.contains(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
                    case PayrollFunctions.PARAM -> params.containsKey(code) ? Optional.of(typeOf(params.get(code)))
                            : Optional.ofNullable(paramTypes.get(code));
                    case PayrollFunctions.ATT ->
                            attendanceCategories.contains(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
                    case PayrollFunctions.EMP -> EmployeeAttribute.byCode(code).map(EmployeeAttribute::type);
                    case PayrollFunctions.YTD -> YtdCodes.TOTALS.contains(code) || components.contains(code)
                            || ytd.containsKey(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
                    case PayrollFunctions.TABLE -> Optional.ofNullable(tables.get(code)).map(Table::valueType);
                    case PayrollFunctions.BANDS ->
                            bands.containsKey(code) ? Optional.of(YflType.DECIMAL) : Optional.empty();
                    default -> Optional.empty();
                };
            }

            @Override
            public List<YflType> parameters(String kind, String code) {
                return PayrollFunctions.TABLE.equals(kind) && tables.containsKey(code) ? tables.get(code).keyTypes()
                        : List.of();
            }
        };
    }

    static YflType typeOf(Object value) {
        return switch (value) {
            case BigDecimal d -> YflType.DECIMAL;
            case Boolean b -> YflType.BOOLEAN;
            case LocalDate d -> YflType.DATE;
            default -> YflType.TEXT;
        };
    }

    @Override
    public BigDecimal element(String componentCode) {
        return elements.getOrDefault(componentCode, BigDecimal.ZERO);
    }

    @Override
    public Optional<Object> param(String key) {
        return Optional.ofNullable(params.get(key));
    }

    @Override
    public BigDecimal attendance(String category) {
        return attendance.getOrDefault(category, BigDecimal.ZERO);
    }

    @Override
    public BigDecimal input(String componentCode) {
        return inputs.getOrDefault(componentCode, BigDecimal.ZERO);
    }

    @Override
    public Optional<Object> employee(EmployeeAttribute attribute) {
        return Optional.ofNullable(employee.get(attribute));
    }

    @Override
    public BigDecimal ytd(String code) {
        return ytd.getOrDefault(code, BigDecimal.ZERO);
    }

    @Override
    public Optional<Object> lookup(String table, List<String> keys) {
        Table t = tables.get(table);
        return t == null ? Optional.empty() : Optional.ofNullable(t.rows().get(String.join("|", keys)));
    }

    @Override
    public List<Band> bands(String table) {
        return bands.getOrDefault(table, List.of());
    }

    @Override
    public BigDecimal prorate(BigDecimal amount) {
        return amount.multiply(prorationFactor, vn.yourhrm.shared.expression.Frame.MC);
    }

    @Override
    public BigDecimal stdDays() {
        return stdDays;
    }

    @Override
    public BigDecimal stdHours() {
        return stdHours;
    }

    @Override
    public BigDecimal segmentDays() {
        return BigDecimal.valueOf(java.time.temporal.ChronoUnit.DAYS.between(segmentStart(), segmentEnd()) + 1);
    }

    @Override
    public LocalDate periodStart() {
        return periodStart;
    }

    @Override
    public LocalDate periodEnd() {
        return periodEnd;
    }

    @Override
    public LocalDate segmentStart() {
        return segmentStart == null ? periodStart : segmentStart;
    }

    @Override
    public LocalDate segmentEnd() {
        return segmentEnd == null ? periodEnd : segmentEnd;
    }
}
