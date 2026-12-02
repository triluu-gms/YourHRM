package vn.yourhrm.payroll.internal.domain.formula;

import static vn.yourhrm.shared.expression.YflType.DATE;
import static vn.yourhrm.shared.expression.YflType.DECIMAL;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;
import java.util.Set;
import java.util.function.Function;
import vn.yourhrm.shared.expression.EvaluationException;
import vn.yourhrm.shared.expression.Frame;
import vn.yourhrm.shared.expression.FunctionDef;
import vn.yourhrm.shared.expression.FunctionSet;
import vn.yourhrm.shared.expression.StandardFunctions;
import vn.yourhrm.shared.expression.YflType;

/**
 * The payroll function set of YFL 1.0 (BR-PAY-005, US-PAY-003/004): the generic functions plus the payroll references,
 * each reading through {@link FormulaContext} only. A bare component code is shorthand for {@code ELEMENT("CODE")}.
 * Every code argument is a string literal checked at save against the reference catalog, so dependencies are static
 * (US-PAY-005) and an unknown code never reaches a run.
 *
 * <p>Reference kinds (also the prefixes stored in {@code pay.formula_version.dependencies}): {@link #ELEMENT},
 * {@link #PARAM}, {@link #ATT}, {@link #INPUT}, {@link #EMP}, {@link #YTD}, {@link #TABLE}, {@link #BANDS}.
 */
public final class PayrollFunctions {

    public static final String ELEMENT = "ELEMENT";
    public static final String PARAM = "PARAM";
    public static final String ATT = "ATT";
    public static final String INPUT = "INPUT";
    public static final String EMP = "EMP";
    public static final String YTD = "YTD";
    public static final String TABLE = "TABLE";
    public static final String BANDS = "BANDS";

    public static final Set<String> KINDS = Set.of(ELEMENT, PARAM, ATT, INPUT, EMP, YTD, TABLE, BANDS);

    public static final Set<String> BRACKET_MODES = Set.of("PROGRESSIVE", "FLAT");

    public static final FunctionSet SET = FunctionSet.builder()
            .addAll(StandardFunctions.SET)
            .add(element()).add(param()).add(simple("ATT", ATT, "số lượng chấm công", "attendance quantity",
                    FormulaContext::attendance,
                    "Số lượng của một loại trong Kết quả chấm công của kỳ/đoạn (ngày, giờ...). Không có dòng: 0.",
                    "The quantity of a category in the Attendance Result of the period/segment (days, hours...). No line: 0.",
                    "ATT(\"WORKED_DAYS\")"))
            .add(simple("INPUT", INPUT, "dữ liệu biến đổi", "variable input", FormulaContext::input,
                    "Dữ liệu biến đổi đã nhập cho thành phần lương trong kỳ (số tiền, hoặc số lượng x đơn giá). Không có: 0.",
                    "The variable input entered for the pay component in the period (amount, or quantity x rate). None: 0.",
                    "INPUT(\"BONUS_KPI\")"))
            .add(simple("YTD", YTD, "số lũy kế", "YTD balance", FormulaContext::ytd,
                    "Số lũy kế từ đầu năm thuế đến hết tháng trước kỳ. Không có: 0.",
                    "The year-to-date balance of the tax year up to the month before the period. None: 0.",
                    "YTD(\"UNIFORM_EXEMPT_YTD\")"))
            .add(emp()).add(lookup()).add(bracket()).add(prorate())
            .add(contextValue("STD_DAYS", DECIMAL, FormulaContext::stdDays, "Ngày công chuẩn của kỳ (BR-PAY-009).",
                    "Standard days of the period (BR-PAY-009)."))
            .add(contextValue("STD_HOURS", DECIMAL, FormulaContext::stdHours, "Giờ công chuẩn của kỳ.",
                    "Standard hours of the period."))
            .add(contextValue("SEGMENT_DAYS", DECIMAL, FormulaContext::segmentDays,
                    "Số ngày dương lịch của đoạn đang tính.", "Calendar days of the segment being calculated."))
            .add(contextValue("PERIOD_START", DATE, FormulaContext::periodStart, "Ngày đầu kỳ lương.",
                    "First day of the pay period."))
            .add(contextValue("PERIOD_END", DATE, FormulaContext::periodEnd, "Ngày cuối kỳ lương.",
                    "Last day of the pay period."))
            .add(contextValue("SEGMENT_START", DATE, FormulaContext::segmentStart, "Ngày đầu đoạn đang tính.",
                    "First day of the segment."))
            .add(contextValue("SEGMENT_END", DATE, FormulaContext::segmentEnd, "Ngày cuối đoạn đang tính.",
                    "Last day of the segment."))
            .bareReference("ELEMENT")
            .build();

    private PayrollFunctions() {
    }

    private static FormulaContext ctx(Frame f) {
        return f.context(FormulaContext.class);
    }

    private static FunctionDef element() {
        return FunctionDef.builder("ELEMENT").args(1)
                .dependency(0, ELEMENT, "thành phần lương", "pay component")
                .signature(s -> DECIMAL)
                .strict((f, a) -> ctx(f).element((String) a[0]))
                .doc("ELEMENT(\"CODE\")  hoặc / or  CODE",
                        "Giá trị của thành phần lương khác của cùng nhân viên và đoạn. Viết tắt: chỉ ghi mã. Không thuộc cơ cấu của nhân viên: 0.",
                        "The value of another pay component for the same employee and segment. Shorthand: just the code. Not in the employee's structure: 0.",
                        "ROUND(BASIC * 0.1, 0, \"HALF_UP\")")
                .build();
    }

    private static FunctionDef param() {
        return FunctionDef.builder("PARAM").args(1)
                .dependency(0, PARAM, "tham số pháp lý", "legal parameter")
                .signature(s -> s.referenceType(0))
                .strict((f, a) -> {
                    String key = (String) a[0];
                    Object v = ctx(f).param(key).orElseThrow(() -> error("PARAM_MISSING",
                            "Bộ tham số pháp lý không có \"" + key + "\" tại ngày tính",
                            "The legal pack has no \"" + key + "\" on the calculation date", key));
                    return PayrollCatalog.normalise(v);
                })
                .doc("PARAM(\"key\")",
                        "Tham số pháp lý có hiệu lực tại ngày đầu đoạn (Legal Parameter Service), đã đóng băng cho run. Không có: lỗi tính toán.",
                        "The legal parameter in force on the segment start (Legal Parameter Service), frozen for the run. Missing: a calculation error.",
                        "MIN(ALLOW_MEAL, PARAM(\"pit.meal_allowance_cap\"))")
                .build();
    }

    private static FunctionDef simple(String name, String kind, String labelVi, String labelEn,
            java.util.function.BiFunction<FormulaContext, String, BigDecimal> read, String vi, String en,
            String example) {
        return FunctionDef.builder(name).args(1)
                .dependency(0, kind, labelVi, labelEn)
                .signature(s -> DECIMAL)
                .strict((f, a) -> read.apply(ctx(f), (String) a[0]))
                .doc(name + "(\"CODE\")", vi, en, example)
                .build();
    }

    private static FunctionDef emp() {
        return FunctionDef.builder("EMP").args(1)
                .dependency(0, EMP, "thuộc tính nhân viên", "employee attribute")
                .signature(s -> s.referenceType(0))
                .strict((f, a) -> {
                    EmployeeAttribute attr = EmployeeAttribute.byCode((String) a[0]).orElseThrow();
                    Optional<Object> v = ctx(f).employee(attr);
                    if (v.isEmpty() && attr.required()) {
                        throw error("ATTRIBUTE_MISSING", "Nhân viên chưa có " + attr.labelVi(),
                                "The employee has no " + attr.labelEn(), attr.code());
                    }
                    return v.orElse(null);
                })
                .doc("EMP(\"attribute\")",
                        "Thuộc tính của nhân viên trong danh sách cho phép (hire_date, worker_category, employee_category, contract_type, pay_basis, tax_residency, grade_code, agreed_salary...). Thuộc tính bắt buộc bị thiếu: lỗi tính toán; tùy chọn: để trống.",
                        "An employee attribute from the allow-list (hire_date, worker_category, employee_category, contract_type, pay_basis, tax_residency, grade_code, agreed_salary...). A missing required one: a calculation error; an optional one: blank.",
                        "MONTHS_BETWEEN(EMP(\"hire_date\"), PERIOD_END())")
                .build();
    }

    private static FunctionDef lookup() {
        return FunctionDef.builder("LOOKUP").args(2, 4)
                .dependency(0, TABLE, "bảng tra cứu", "lookup table")
                .signature(s -> {
                    List<YflType> keys = s.referenceParameters(0);
                    if (keys.size() != s.argCount() - 1) {
                        s.error(-1, "YFL-TYP-002", "LOOKUP(\"" + s.literal(0) + "\", ...)", keys.size() + 1,
                                s.argCount());
                        return null;
                    }
                    for (int i = 0; i < keys.size(); i++) {
                        if (!s.expect(i + 1, keys.get(i))) {
                            return null;
                        }
                    }
                    return s.referenceType(0);
                })
                .strict((f, a) -> {
                    String table = (String) a[0];
                    List<String> keys = new ArrayList<>(a.length - 1);
                    for (int i = 1; i < a.length; i++) {
                        keys.add(LookupKeys.canonical(a[i]));
                    }
                    return ctx(f).lookup(table, keys).orElseThrow(() -> error("LOOKUP_KEY_MISSING",
                            "Bảng \"" + table + "\" không có dòng cho " + keys, "Table \"" + table + "\" has no row for "
                                    + keys, table, String.join("|", keys)));
                })
                .doc("LOOKUP(\"TABLE\", key1, [key2], [key3])",
                        "Giá trị trong bảng tra cứu (hoặc thang lương: khóa mã ngạch, mã bậc) có hiệu lực tại ngày đầu đoạn. Khóa phải đúng kiểu. Không có dòng: lỗi tính toán, không bao giờ là 0.",
                        "The value of a lookup table (or pay scale: keys grade code, step code) in force on the segment start. Keys are typed. No row: a calculation error, never 0.",
                        "LOOKUP(\"SCALE_OFFICE\", EMP(\"grade_code\"), EMP(\"step_code\"))")
                .build();
    }

    private static FunctionDef bracket() {
        return FunctionDef.builder("BRACKET").args(3)
                .dependency(1, BANDS, "bảng bậc lũy tiến", "band table")
                .literal(2)
                .signature(s -> {
                    if (!s.expectNumber(0)) {
                        return null;
                    }
                    if (!BRACKET_MODES.contains(s.literal(2))) {
                        s.error(2, "YFL-TYP-009", "BRACKET", 3, s.literal(2), "PROGRESSIVE, FLAT");
                        return null;
                    }
                    return DECIMAL;
                })
                .strict((f, a) -> {
                    BigDecimal x = Frame.num(a[0]);
                    String table = (String) a[1];
                    List<Band> bands = ctx(f).bands(table);
                    return f.checked("PROGRESSIVE".equals(a[2]) ? progressive(x, table, bands) : flat(x, table, bands));
                })
                .doc("BRACKET(amount, \"TABLE\", \"PROGRESSIVE\" | \"FLAT\")",
                        "Tính theo bảng bậc: PROGRESSIVE cộng từng phần của số tiền theo tỷ lệ của bậc chứa phần đó; FLAT áp tỷ lệ (và số cố định) của bậc chứa toàn bộ số tiền. Ngoài các bậc: lỗi tính toán.",
                        "Band calculation: PROGRESSIVE sums each slice of the amount at the rate of its band; FLAT applies the rate (and fixed amount) of the band that contains the whole amount. Outside the bands: a calculation error.",
                        "BRACKET(SALES_AMOUNT, \"COMMISSION_TIERS\", \"FLAT\")")
                .build();
    }

    static BigDecimal progressive(BigDecimal x, String table, List<Band> bands) {
        if (bands.isEmpty() || x.compareTo(bands.get(0).from()) < 0) {
            throw outOfBands(x, table);
        }
        BigDecimal total = BigDecimal.ZERO;
        for (Band b : bands) {
            if (x.compareTo(b.from()) <= 0) {
                break;
            }
            BigDecimal top = b.to() == null || x.compareTo(b.to()) < 0 ? x : b.to();
            total = total.add(top.subtract(b.from(), Frame.MC).multiply(b.rate(), Frame.MC), Frame.MC);
        }
        Band last = bands.get(bands.size() - 1);
        if (last.to() != null && x.compareTo(last.to()) >= 0) {
            throw outOfBands(x, table);
        }
        return total;
    }

    static BigDecimal flat(BigDecimal x, String table, List<Band> bands) {
        for (Band b : bands) {
            if (b.contains(x)) {
                return b.fixed().add(x.multiply(b.rate(), Frame.MC), Frame.MC);
            }
        }
        throw outOfBands(x, table);
    }

    private static EvaluationException outOfBands(BigDecimal x, String table) {
        return error("OUT_OF_BANDS", "Số " + x.toPlainString() + " nằm ngoài các bậc của bảng \"" + table + "\"",
                x.toPlainString() + " is outside the bands of table \"" + table + "\"", table, x.toPlainString());
    }

    private static FunctionDef prorate() {
        return FunctionDef.builder("PRORATE").args(1)
                .signature(s -> s.expectNumber(0) ? DECIMAL : null)
                .strict((f, a) -> f.checked(ctx(f).prorate(Frame.num(a[0]))))
                .doc("PRORATE(amount)",
                        "Tính theo tỷ lệ số tiền theo thiết lập tỷ lệ của thành phần lương đang tính (cơ sở và quy tắc không tính tỷ lệ) cho đoạn. Thành phần không tính tỷ lệ: giữ nguyên.",
                        "Prorates the amount by the proration settings of the pay component being calculated (basis and non-prorated rule) for the segment. A component that is not prorated: unchanged.",
                        "PRORATE(LOOKUP(\"SCALE_OFFICE\", EMP(\"grade_code\"), EMP(\"step_code\")))")
                .build();
    }

    private static FunctionDef contextValue(String name, YflType type, Function<FormulaContext, Object> read,
            String vi, String en) {
        return FunctionDef.builder(name).args(0)
                .signature(s -> type)
                .strict((f, a) -> read.apply(ctx(f)))
                .doc(name + "()", vi, en, name + "()")
                .build();
    }

    static EvaluationException error(String code, String vi, String en, String... args) {
        return EvaluationException.of(code, vi, en, args);
    }

    /** The calculation error codes the payroll functions raise, besides the generic ones. */
    public static final Set<String> CALCULATION_ERRORS = Set.of("PARAM_MISSING", "ATTRIBUTE_MISSING",
            "LOOKUP_KEY_MISSING", "OUT_OF_BANDS");
}
