package vn.yourhrm.attendance.internal.domain.punch;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.LocalTime;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.time.format.ResolverStyle;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;

/**
 * P2C Dev3 (US-ATT-017, BR-ATT-021 (b) / 025): tenant-defined column layouts of punch export files. A layout names, for
 * each field of the standard punch template ({@code ATT_PUNCH_EXCEL}), the header of the tenant's file, and how to
 * read its dates, times and in / out values; {@link #convert} turns the rows of such a file into rows of the standard
 * template, which then go through Core's import engine like a standard file. Pure functions.
 *
 * <p>Columns of biometric data (photo, picture, template) are refused when they are mapped, never converted
 * (NFR-ATT-008). Header matching ignores case, accents, spaces and punctuation.
 */
public final class PunchLayouts {

    public static final String TERMINAL = "terminal";
    public static final String ENROL_ID = "enrol_id";
    public static final String EMPLOYEE_NO = "employee_no";
    public static final String PUNCH_DATE = "punch_date";
    public static final String PUNCH_TIME = "punch_time";
    public static final String DATE_TIME = "date_time";
    public static final String DIRECTION = "direction";
    public static final String VERIFY_METHOD = "verify_method";
    public static final List<String> FIELDS = List.of(TERMINAL, ENROL_ID, EMPLOYEE_NO, PUNCH_DATE, PUNCH_TIME,
            DATE_TIME, DIRECTION, VERIFY_METHOD);
    /** The columns of the standard template written by {@link #convert} (its column keys). */
    public static final List<String> STANDARD_COLUMNS = List.of(TERMINAL, ENROL_ID, EMPLOYEE_NO, PUNCH_DATE,
            PUNCH_TIME, DIRECTION, VERIFY_METHOD);
    private static final Set<String> BIOMETRIC_HEADERS = Set.of("PHOTO", "PICTURE", "IMAGE", "ANH", "HINHANH",
            "TEMPLATE", "BIOMETRICTEMPLATE", "FINGERPRINTTEMPLATE", "FACETEMPLATE", "FACEDATA", "FPDATA");

    private PunchLayouts() {
    }

    /** A layout as stored ({@code att.punch_import_layout}). */
    public record Layout(String code, int headerRow, Map<String, String> columns, String datePattern,
            String timePattern, String dateTimePattern, List<String> directionIn, List<String> directionOut,
            String defaultTerminal) {

        public Layout {
            columns = columns == null ? Map.of() : Map.copyOf(columns);
            directionIn = directionIn == null ? List.of() : List.copyOf(directionIn);
            directionOut = directionOut == null ? List.of() : List.copyOf(directionOut);
        }
    }

    /** A row of the standard template (values as the template reads them: ISO date, HH:mm:ss, IN / OUT). */
    public record StandardRow(int sourceRow, String terminal, String enrolId, String employeeNo, LocalDate date,
            LocalTime time, String direction, String verifyMethod) {
    }

    /** A row of the file that could not be converted (1-based row number of the file). */
    public record RowError(int row, String field, String code) {
    }

    public record Converted(List<StandardRow> rows, List<RowError> errors, List<String> unmappedHeaders) {
    }

    /** Problems of a layout definition (empty = valid). */
    public static List<String> validate(Layout l) {
        List<String> out = new ArrayList<>();
        if (l.headerRow() < 1 || l.headerRow() > 50) {
            out.add("header-row-out-of-range");
        }
        for (Map.Entry<String, String> e : l.columns().entrySet()) {
            if (!FIELDS.contains(e.getKey())) {
                out.add("unknown-field:" + e.getKey());
            } else if (e.getValue() == null || e.getValue().isBlank() || e.getValue().length() > 100) {
                out.add("invalid-header:" + e.getKey());
            } else if (BIOMETRIC_HEADERS.contains(PunchParsing.token(e.getValue()))) {
                out.add("biometric-column-refused:" + e.getKey());
            }
        }
        boolean combined = l.columns().containsKey(DATE_TIME);
        boolean split = l.columns().containsKey(PUNCH_DATE) || l.columns().containsKey(PUNCH_TIME);
        if (combined == split || (split && !(l.columns().containsKey(PUNCH_DATE)
                && l.columns().containsKey(PUNCH_TIME)))) {
            out.add("date-time-columns: map either date_time, or punch_date and punch_time");
        }
        if (!l.columns().containsKey(ENROL_ID) && !l.columns().containsKey(EMPLOYEE_NO)) {
            out.add("person-column: map enrol_id or employee_no");
        }
        for (String[] p : new String[][] {{"date_pattern", l.datePattern()}, {"time_pattern", l.timePattern()},
                {"date_time_pattern", l.dateTimePattern()}}) {
            if (p[1] != null && !p[1].isBlank()) {
                try {
                    DateTimeFormatter.ofPattern(p[1]);
                } catch (IllegalArgumentException e) {
                    out.add("invalid-pattern:" + p[0]);
                }
            }
        }
        Set<String> ins = tokens(l.directionIn());
        if (tokens(l.directionOut()).stream().anyMatch(ins::contains)) {
            out.add("direction-value-both-in-and-out");
        }
        return out;
    }

    /**
     * Converts the rows of a file (row 1 = first row of the sheet; cells as text, Excel dates already written as ISO
     * {@code yyyy-MM-dd[THH:mm:ss]}) with layout {@code l}. Rows above the header row are skipped, blank rows too.
     */
    public static Converted convert(Layout l, List<List<String>> fileRows) {
        if (fileRows.size() < l.headerRow()) {
            return new Converted(List.of(), List.of(new RowError(l.headerRow(), null, "header-row-missing")),
                    List.of());
        }
        List<String> headers = fileRows.get(l.headerRow() - 1);
        Map<String, Integer> index = new HashMap<>();
        for (int i = 0; i < headers.size(); i++) {
            index.putIfAbsent(PunchParsing.token(headers.get(i)), i);
        }
        Map<String, Integer> col = new LinkedHashMap<>();
        List<RowError> errors = new ArrayList<>();
        for (Map.Entry<String, String> e : l.columns().entrySet()) {
            Integer i = index.get(PunchParsing.token(e.getValue()));
            if (i == null) {
                errors.add(new RowError(l.headerRow(), e.getKey(), "header-not-found"));
            } else {
                col.put(e.getKey(), i);
            }
        }
        List<String> unmapped = new ArrayList<>();
        for (int i = 0; i < headers.size(); i++) {
            if (!col.containsValue(i) && headers.get(i) != null && !headers.get(i).isBlank()) {
                unmapped.add(headers.get(i).strip());
            }
        }
        if (!errors.isEmpty()) {
            return new Converted(List.of(), errors, unmapped);
        }
        DateTimeFormatter dateF = formatter(l.datePattern());
        DateTimeFormatter timeF = formatter(l.timePattern());
        DateTimeFormatter dateTimeF = formatter(l.dateTimePattern());
        Set<String> ins = tokens(l.directionIn());
        Set<String> outs = tokens(l.directionOut());
        List<StandardRow> rows = new ArrayList<>();
        for (int r = l.headerRow(); r < fileRows.size(); r++) {
            List<String> cells = fileRows.get(r);
            if (cells.stream().allMatch(c -> c == null || c.isBlank())) {
                continue;
            }
            int rowNo = r + 1;
            try {
                LocalDate date;
                LocalTime time;
                if (col.containsKey(DATE_TIME)) {
                    LocalDateTime at = dateTime(cell(cells, col.get(DATE_TIME)), dateTimeF);
                    date = at.toLocalDate();
                    time = at.toLocalTime();
                } else {
                    date = date(cell(cells, col.get(PUNCH_DATE)), dateF);
                    time = time(cell(cells, col.get(PUNCH_TIME)), timeF);
                }
                String rawDir = col.containsKey(DIRECTION) ? cell(cells, col.get(DIRECTION)) : null;
                String dir = direction(rawDir, ins, outs);
                if (dir == null) {
                    errors.add(new RowError(rowNo, DIRECTION, "invalid-direction"));
                    continue;
                }
                String terminal = col.containsKey(TERMINAL) ? blankToNull(cell(cells, col.get(TERMINAL))) : null;
                rows.add(new StandardRow(rowNo, terminal != null ? terminal : blankToNull(l.defaultTerminal()),
                        col.containsKey(ENROL_ID) ? blankToNull(cell(cells, col.get(ENROL_ID))) : null,
                        col.containsKey(EMPLOYEE_NO) ? blankToNull(cell(cells, col.get(EMPLOYEE_NO))) : null,
                        date, time.withNano(0), dir,
                        col.containsKey(VERIFY_METHOD) ? PunchParsing.verifyMethod(cell(cells,
                                col.get(VERIFY_METHOD))) : null));
            } catch (DateTimeParseException | IllegalArgumentException e) {
                errors.add(new RowError(rowNo, col.containsKey(DATE_TIME) ? DATE_TIME : PUNCH_DATE, "invalid-time"));
            }
        }
        return new Converted(rows, errors, unmapped);
    }

    private static String direction(String raw, Set<String> ins, Set<String> outs) {
        String k = PunchParsing.token(raw);
        if (!k.isEmpty() && ins.contains(k)) {
            return "IN";
        }
        if (!k.isEmpty() && outs.contains(k)) {
            return "OUT";
        }
        return PunchParsing.direction(raw);
    }

    private static LocalDate date(String v, DateTimeFormatter f) {
        if (f != null) {
            return LocalDate.parse(v.strip(), f);
        }
        String s = v.strip();
        int t = s.indexOf('T');
        return PunchParsing.date(t == 10 ? s.substring(0, 10) : s);
    }

    private static LocalTime time(String v, DateTimeFormatter f) {
        if (f != null) {
            return LocalTime.parse(v.strip(), f);
        }
        String s = v.strip();
        int t = s.indexOf('T');
        return PunchParsing.time(t >= 0 ? s.substring(t + 1) : s);
    }

    private static LocalDateTime dateTime(String v, DateTimeFormatter f) {
        return f != null ? LocalDateTime.parse(v.strip(), f) : PunchParsing.dateTime(v);
    }

    private static DateTimeFormatter formatter(String pattern) {
        return pattern == null || pattern.isBlank() ? null
                : DateTimeFormatter.ofPattern(pattern.replace("yyyy", "uuuu"), Locale.ENGLISH)
                        .withResolverStyle(ResolverStyle.STRICT);
    }

    private static String cell(List<String> cells, int i) {
        String v = i < cells.size() ? cells.get(i) : null;
        return v == null ? "" : v;
    }

    private static String blankToNull(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private static Set<String> tokens(List<String> values) {
        Set<String> out = new java.util.HashSet<>();
        values.forEach(v -> {
            String k = PunchParsing.token(v);
            if (!k.isEmpty()) {
                out.add(k);
            }
        });
        return out;
    }
}
