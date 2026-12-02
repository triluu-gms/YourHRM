package vn.yourhrm.shared.expression;

import static vn.yourhrm.shared.expression.YflType.BOOLEAN;
import static vn.yourhrm.shared.expression.YflType.DATE;
import static vn.yourhrm.shared.expression.YflType.DECIMAL;
import static vn.yourhrm.shared.expression.YflType.INTEGER;
import static vn.yourhrm.shared.expression.YflType.TABLE;
import static vn.yourhrm.shared.expression.YflType.TEXT;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.DateTimeException;
import java.time.LocalDate;
import java.time.temporal.ChronoUnit;
import java.util.Map;

/**
 * The generic functions of YFL 1.0, available to every host (US-PAY-003): logic ({@code IF}, {@code CASE},
 * {@code AND}, {@code OR}, {@code NOT}, {@code ISBLANK}), numbers ({@code MIN}, {@code MAX}, {@code ABS},
 * {@code ROUND}) and dates ({@code DATE}, {@code YEAR}, {@code MONTH}, {@code DAY}, {@code EOMONTH}, {@code EDATE},
 * {@code DAYS_BETWEEN}, {@code MONTHS_BETWEEN}). There is no TODAY: dates come from the host context, so results are
 * deterministic.
 */
public final class StandardFunctions {

    /** ROUND modes; the mode is mandatory, there is no silent default. */
    public static final Map<String, RoundingMode> ROUNDING_MODES = Map.of("HALF_UP", RoundingMode.HALF_UP,
            "HALF_EVEN", RoundingMode.HALF_EVEN, "DOWN", RoundingMode.DOWN, "UP", RoundingMode.UP, "FLOOR",
            RoundingMode.FLOOR, "CEILING", RoundingMode.CEILING);

    public static final FunctionSet SET = FunctionSet.builder()
            .add(ifFn()).add(caseFn()).add(logic("AND", true)).add(logic("OR", false)).add(not()).add(isBlank())
            .add(minMax("MIN", true)).add(minMax("MAX", false)).add(abs()).add(round())
            .add(date()).add(datePart("YEAR")).add(datePart("MONTH")).add(datePart("DAY"))
            .add(monthShift("EOMONTH", true)).add(monthShift("EDATE", false))
            .add(between("DAYS_BETWEEN", ChronoUnit.DAYS)).add(between("MONTHS_BETWEEN", ChronoUnit.MONTHS))
            .build();

    private StandardFunctions() {
    }

    /** {@code value} rounded per {@code mode} to {@code digits} decimals; negative digits round to tens, thousands. */
    public static BigDecimal round(BigDecimal value, int digits, RoundingMode mode) {
        BigDecimal r = value.setScale(digits, mode);
        return r.scale() < 0 ? r.setScale(0) : r;
    }

    private static FunctionDef ifFn() {
        return FunctionDef.builder("IF").args(3)
                .signature(s -> {
                    if (!s.expect(0, BOOLEAN)) {
                        return null;
                    }
                    YflType t = YflType.common(s.argType(1), s.argType(2));
                    if (t == null || t == TABLE) {
                        s.error(-1, "YFL-TYP-006", "IF", s.argType(1), s.argType(2));
                        return null;
                    }
                    return t;
                })
                .lazy((f, a) -> Frame.bool(a[0].eval(f)) ? a[1].eval(f) : a[2].eval(f))
                .doc("IF(condition, value_if_true, value_if_false)",
                        "Trả về giá trị thứ hai nếu điều kiện đúng, ngược lại giá trị thứ ba. Chỉ tính nhánh được chọn.",
                        "Returns the second value when the condition is true, otherwise the third. Only the chosen branch is evaluated.",
                        "IF(EMP(\"worker_category\") = \"EXPAT\", 0, BASIC * 0.08)")
                .build();
    }

    private static FunctionDef caseFn() {
        return FunctionDef.builder("CASE").varargs(3)
                .signature(s -> {
                    int n = s.argCount();
                    boolean hasElse = (n - 1) % 2 == 1;
                    YflType subject = s.argType(0);
                    if (subject == TABLE) {
                        s.error(0, "YFL-TYP-003", "CASE", 1, TEXT, TABLE);
                        return null;
                    }
                    YflType result = null;
                    int pairsEnd = hasElse ? n - 1 : n;
                    for (int i = 1; i < pairsEnd; i += 2) {
                        YflType key = YflType.common(subject, s.argType(i));
                        if (key == null) {
                            s.error(i, "YFL-TYP-003", "CASE", i + 1, subject, s.argType(i));
                            return null;
                        }
                        result = merge(s, result, s.argType(i + 1));
                        if (result == null) {
                            return null;
                        }
                    }
                    return hasElse ? merge(s, result, s.argType(n - 1)) : result;
                })
                .lazy((f, a) -> {
                    Object subject = Frame.notBlank(a[0].eval(f));
                    boolean hasElse = (a.length - 1) % 2 == 1;
                    int pairsEnd = hasElse ? a.length - 1 : a.length;
                    for (int i = 1; i < pairsEnd; i += 2) {
                        if (Compiler.compare(subject, Frame.notBlank(a[i].eval(f))) == 0) {
                            return a[i + 1].eval(f);
                        }
                    }
                    if (hasElse) {
                        return a[a.length - 1].eval(f);
                    }
                    throw Messages.calc("NO_CASE_MATCH", display(subject));
                })
                .doc("CASE(value, match1, result1, [match2, result2, ...], [default])",
                        "So khớp giá trị với từng giá trị so sánh và trả về kết quả tương ứng; giá trị mặc định nếu không khớp. Không khớp và không có mặc định là lỗi tính toán.",
                        "Matches the value against each match and returns its result; the default when none matches. No match and no default is a calculation error.",
                        "CASE(EMP(\"contract_type\"), \"INDEFINITE\", 1, \"FIXED\", 0.8, 0)")
                .build();
    }

    private static YflType merge(CallSite s, YflType acc, YflType next) {
        if (acc == null) {
            if (next == TABLE) {
                s.error(-1, "YFL-TYP-006", s.function(), TABLE, TABLE);
                return null;
            }
            return next;
        }
        YflType t = YflType.common(acc, next);
        if (t == null) {
            s.error(-1, "YFL-TYP-006", s.function(), acc, next);
        }
        return t;
    }

    private static FunctionDef logic(String name, boolean and) {
        return FunctionDef.builder(name).varargs(1)
                .signature(s -> {
                    for (int i = 0; i < s.argCount(); i++) {
                        if (!s.expect(i, BOOLEAN)) {
                            return null;
                        }
                    }
                    return BOOLEAN;
                })
                .lazy((f, a) -> {
                    for (Eval e : a) {
                        boolean v = Frame.bool(e.eval(f));
                        if (and != v) {
                            return v;
                        }
                    }
                    return and;
                })
                .doc(name + "(condition1, [condition2, ...])",
                        and ? "Đúng khi mọi điều kiện đều đúng; dừng ở điều kiện sai đầu tiên."
                                : "Đúng khi có ít nhất một điều kiện đúng; dừng ở điều kiện đúng đầu tiên.",
                        and ? "True when every condition is true; stops at the first false one."
                                : "True when at least one condition is true; stops at the first true one.",
                        name + "(EMP(\"tax_residency\") = \"RESIDENT\", GROSS > 0)")
                .build();
    }

    private static FunctionDef not() {
        return FunctionDef.builder("NOT").args(1)
                .signature(s -> s.expect(0, BOOLEAN) ? BOOLEAN : null)
                .strict((f, a) -> !Frame.bool(a[0]))
                .doc("NOT(condition)", "Phủ định điều kiện.", "Negates the condition.",
                        "NOT(EMP(\"is_trade_union_member\"))")
                .build();
    }

    private static FunctionDef isBlank() {
        return FunctionDef.builder("ISBLANK").args(1)
                .signature(s -> {
                    if (s.argType(0) == TABLE) {
                        s.error(0, "YFL-TYP-003", "ISBLANK", 1, TEXT, TABLE);
                        return null;
                    }
                    return BOOLEAN;
                })
                .acceptsBlank()
                .strict((f, a) -> a[0] == null)
                .doc("ISBLANK(value)",
                        "Đúng khi giá trị đang trống (ví dụ một thuộc tính tùy chọn chưa có).",
                        "True when the value is blank (for example an optional attribute that is not set).",
                        "IF(ISBLANK(EMP(\"end_date\")), PERIOD_END(), EMP(\"end_date\"))")
                .build();
    }

    private static FunctionDef minMax(String name, boolean min) {
        return FunctionDef.builder(name).varargs(1)
                .signature(s -> s.expectNumbers(0) ? s.numericResult(0) : null)
                .strict((f, a) -> {
                    BigDecimal best = Frame.num(a[0]);
                    for (int i = 1; i < a.length; i++) {
                        BigDecimal v = Frame.num(a[i]);
                        int c = v.compareTo(best);
                        if (min ? c < 0 : c > 0) {
                            best = v;
                        }
                    }
                    return best;
                })
                .doc(name + "(number1, [number2, ...])",
                        min ? "Số nhỏ nhất." : "Số lớn nhất.", min ? "The smallest number." : "The largest number.",
                        min ? "MIN(ALLOW_MEAL, PARAM(\"pit.meal_allowance_cap\"))" : "MAX(0, GROSS - DEDUCTIONS)")
                .build();
    }

    private static FunctionDef abs() {
        return FunctionDef.builder("ABS").args(1)
                .signature(s -> s.expectNumber(0) ? s.argType(0) : null)
                .strict((f, a) -> Frame.num(a[0]).abs())
                .doc("ABS(number)", "Giá trị tuyệt đối.", "The absolute value.", "ABS(NET_DIFF)")
                .build();
    }

    private static FunctionDef round() {
        return FunctionDef.builder("ROUND").args(3).literal(2)
                .signature(s -> {
                    if (!s.expectNumber(0) || !s.expect(1, INTEGER)) {
                        return null;
                    }
                    if (!ROUNDING_MODES.containsKey(s.literal(2))) {
                        s.error(2, "YFL-TYP-007", s.literal(2));
                        return null;
                    }
                    return DECIMAL;
                })
                .strict((f, a) -> {
                    int digits = Frame.intValue(a[1]);
                    if (digits < -20 || digits > 20) {
                        throw Messages.calc("ROUND_DIGITS", digits);
                    }
                    return f.checked(round(Frame.num(a[0]), digits, ROUNDING_MODES.get(Frame.text(a[2]))));
                })
                .doc("ROUND(number, digits, \"MODE\")",
                        "Làm tròn đến số chữ số thập phân (số âm: làm tròn đến hàng chục, nghìn...). Chế độ bắt buộc: HALF_UP, HALF_EVEN, DOWN, UP, FLOOR, CEILING.",
                        "Rounds to the number of decimals (negative: to tens, thousands...). The mode is mandatory: HALF_UP, HALF_EVEN, DOWN, UP, FLOOR, CEILING.",
                        "ROUND(BASIC / STD_DAYS() * ATT(\"WORKED_DAYS\"), -3, \"HALF_UP\")")
                .build();
    }

    private static FunctionDef date() {
        return FunctionDef.builder("DATE").args(3)
                .signature(s -> s.expect(0, INTEGER) && s.expect(1, INTEGER) && s.expect(2, INTEGER) ? DATE : null)
                .strict((f, a) -> {
                    int y = Frame.intValue(a[0]);
                    int m = Frame.intValue(a[1]);
                    int d = Frame.intValue(a[2]);
                    try {
                        return LocalDate.of(y, m, d);
                    } catch (DateTimeException e) {
                        throw Messages.calc("INVALID_DATE", y + "-" + m + "-" + d);
                    }
                })
                .doc("DATE(year, month, day)", "Tạo một ngày.", "Builds a date.", "DATE(2027, 1, 1)")
                .build();
    }

    private static FunctionDef datePart(String name) {
        return FunctionDef.builder(name).args(1)
                .signature(s -> s.expect(0, DATE) ? INTEGER : null)
                .strict((f, a) -> {
                    LocalDate d = Frame.date(a[0]);
                    int v = switch (name) {
                        case "YEAR" -> d.getYear();
                        case "MONTH" -> d.getMonthValue();
                        default -> d.getDayOfMonth();
                    };
                    return BigDecimal.valueOf(v);
                })
                .doc(name + "(date)",
                        switch (name) {
                            case "YEAR" -> "Năm của ngày.";
                            case "MONTH" -> "Tháng (1-12) của ngày.";
                            default -> "Ngày trong tháng (1-31).";
                        },
                        switch (name) {
                            case "YEAR" -> "The year of the date.";
                            case "MONTH" -> "The month (1-12) of the date.";
                            default -> "The day of the month (1-31).";
                        },
                        name + "(PERIOD_END())")
                .build();
    }

    private static FunctionDef monthShift(String name, boolean endOfMonth) {
        return FunctionDef.builder(name).args(2)
                .signature(s -> s.expect(0, DATE) && s.expect(1, INTEGER) ? DATE : null)
                .strict((f, a) -> {
                    LocalDate shifted = Frame.date(a[0]).plusMonths(Frame.intValue(a[1]));
                    return endOfMonth ? shifted.withDayOfMonth(shifted.lengthOfMonth()) : shifted;
                })
                .doc(name + "(date, months)",
                        endOfMonth ? "Ngày cuối tháng, sau khi cộng số tháng."
                                : "Cộng số tháng; ngày vượt quá cuối tháng được đưa về ngày cuối tháng.",
                        endOfMonth ? "The last day of the month, after adding the months."
                                : "Adds the months; a day past the month's end becomes its last day.",
                        name + "(EMP(\"hire_date\"), 2)")
                .build();
    }

    private static FunctionDef between(String name, ChronoUnit unit) {
        return FunctionDef.builder(name).args(2)
                .signature(s -> s.expect(0, DATE) && s.expect(1, DATE) ? INTEGER : null)
                .strict((f, a) -> BigDecimal.valueOf(unit.between(Frame.date(a[0]), Frame.date(a[1]))))
                .doc(name + "(from, to)",
                        unit == ChronoUnit.DAYS ? "Số ngày từ ngày đầu đến ngày sau (âm nếu ngược lại)."
                                : "Số tháng tròn từ ngày đầu đến ngày sau (âm nếu ngược lại).",
                        unit == ChronoUnit.DAYS ? "Days from the first date to the second (negative if reversed)."
                                : "Whole months from the first date to the second (negative if reversed).",
                        name + "(EMP(\"hire_date\"), PERIOD_END())")
                .build();
    }

    private static String display(Object v) {
        return v instanceof BigDecimal b ? b.toPlainString() : String.valueOf(v);
    }
}
