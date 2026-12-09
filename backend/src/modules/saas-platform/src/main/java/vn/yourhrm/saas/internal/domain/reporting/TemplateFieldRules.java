package vn.yourhrm.saas.internal.domain.reporting;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.regex.Pattern;
import java.util.regex.PatternSyntaxException;
import vn.yourhrm.saas.api.StatutoryTemplates.Field;
import vn.yourhrm.saas.api.StatutoryTemplates.Problem;

/**
 * The field mapping of a statutory template (US-SAAS-050 / 051): the definitions are checked when a template is
 * drafted, and the values a module fills in are checked against them (required, type, length, pattern), every
 * problem reported with its field and line, before any file is produced.
 */
public final class TemplateFieldRules {

    public static final Set<String> SECTIONS = Set.of("HEADER", "ROW");
    public static final Set<String> TYPES = Set.of("TEXT", "NUMBER", "DATE");
    private static final Pattern KEY = Pattern.compile("^[a-z][a-z0-9_.]*$");
    private static final DateTimeFormatter VN = DateTimeFormatter.ofPattern("dd/MM/yyyy");

    private TemplateFieldRules() {
    }

    /** Problems of the definitions themselves; empty = a usable mapping. */
    public static List<String> checkDefinitions(List<Field> fields) {
        List<String> out = new ArrayList<>();
        java.util.Set<String> seen = new java.util.HashSet<>();
        for (Field f : fields) {
            if (f.key() == null || !KEY.matcher(f.key()).matches()) {
                out.add("Field key " + f.key() + " must match " + KEY.pattern());
                continue;
            }
            if (!seen.add(f.key())) {
                out.add("Field " + f.key() + " is defined twice");
            }
            if (!SECTIONS.contains(f.section())) {
                out.add("Field " + f.key() + ": section must be one of " + SECTIONS);
            }
            if (!TYPES.contains(f.type())) {
                out.add("Field " + f.key() + ": type must be one of " + TYPES);
            }
            if (f.maxLength() != null && f.maxLength() < 1) {
                out.add("Field " + f.key() + ": maxLength must be positive");
            }
            if (f.pattern() != null) {
                try {
                    Pattern.compile(f.pattern());
                } catch (PatternSyntaxException e) {
                    out.add("Field " + f.key() + ": invalid pattern " + f.pattern());
                }
            }
        }
        return out;
    }

    /** Problems of the filled values; {@code row} of a problem is 1-based for ROW fields. */
    public static List<Problem> checkValues(List<Field> fields, Map<String, Object> header,
            List<Map<String, Object>> rows) {
        List<Problem> out = new ArrayList<>();
        for (Field f : fields) {
            if ("HEADER".equals(f.section())) {
                check(f, header == null ? null : header.get(f.key()), null, out);
            }
        }
        if (rows != null) {
            for (int i = 0; i < rows.size(); i++) {
                for (Field f : fields) {
                    if ("ROW".equals(f.section())) {
                        check(f, rows.get(i).get(f.key()), i + 1, out);
                    }
                }
            }
        }
        return out;
    }

    private static void check(Field f, Object v, Integer row, List<Problem> out) {
        String s = v == null ? null : v.toString();
        if (s == null || s.isBlank()) {
            if (f.required()) {
                out.add(new Problem(f.key(), row, null, null, "Bắt buộc / required"));
            }
            return;
        }
        if (f.maxLength() != null && s.length() > f.maxLength()) {
            out.add(new Problem(f.key(), row, null, null, "Dài hơn " + f.maxLength() + " ký tự / longer than "
                    + f.maxLength()));
        }
        if ("NUMBER".equals(f.type()) && !(v instanceof BigDecimal || v instanceof Long || v instanceof Integer)) {
            try {
                new BigDecimal(s.strip());
            } catch (NumberFormatException e) {
                out.add(new Problem(f.key(), row, null, null, "Không phải số / not a number"));
            }
        }
        if ("DATE".equals(f.type()) && !(v instanceof LocalDate) && date(s) == null) {
            out.add(new Problem(f.key(), row, null, null, "Không phải ngày / not a date"));
        }
        if (f.pattern() != null && !Pattern.matches(f.pattern(), s)) {
            out.add(new Problem(f.key(), row, null, null, "Sai định dạng / does not match " + f.pattern()));
        }
    }

    /** ISO or dd/MM/yyyy; null when neither. */
    public static LocalDate date(String s) {
        try {
            return LocalDate.parse(s.strip());
        } catch (DateTimeParseException e) {
            try {
                return LocalDate.parse(s.strip(), VN);
            } catch (DateTimeParseException e2) {
                return null;
            }
        }
    }
}
