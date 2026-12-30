package vn.yourhrm.recruitment.internal.pipeline;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Screening questions of an opening and the candidate's answers (BR-REC-028). Knock-out answers only FLAG the
 * application ({@code knockout_flag}); nothing is rejected automatically (BR-REC-026).
 *
 * <p>Question shape in {@code job_opening.screening_questions} (array): {@code {"code", "type", "required",
 * "options", "knockout_answer", "knockout_min", "knockout_max"}} with type YES_NO (answer true/false), CHOICE (one of
 * {@code options}), NUMBER, TEXT. Knock-out: YES_NO / CHOICE when the answer equals {@code knockout_answer} (a value
 * or a list of values); NUMBER when below {@code knockout_min} or above {@code knockout_max} (a bare numeric
 * {@code knockout_answer} counts as the minimum); TEXT never. The opening editor writes the same keys in camel case
 * ({@code knockoutAnswer}, {@code knockoutMin}, {@code knockoutMax}); both spellings are read.
 *
 * <p>Stored answers (application {@code screening_answers}): {@code [{"code", "answer", "knockout"}]}.
 */
public final class ScreeningRules {

    /** Evaluated answers and whether any knock-out matched. */
    public record Evaluation(List<Map<String, Object>> answers, boolean knockout, List<String> knockoutCodes) {
    }

    private ScreeningRules() {
    }

    @SuppressWarnings("unchecked")
    public static Evaluation evaluate(List<Map<String, Object>> questions, Map<String, Object> given) {
        Map<String, Object> answers = given == null ? Map.of() : given;
        List<Map<String, Object>> out = new ArrayList<>();
        List<String> knocked = new ArrayList<>();
        for (Map<String, Object> q : questions == null ? List.<Map<String, Object>>of() : questions) {
            String code = Objects.toString(q.get("code"), null);
            if (code == null) {
                continue;
            }
            String type = Objects.toString(q.getOrDefault("type", "TEXT"));
            Object a = answers.get(code);
            if (a == null || (a instanceof String s && s.isBlank())) {
                if (Boolean.TRUE.equals(q.get("required"))) {
                    throw ApiException.unprocessable("screening-answer-required",
                            "Screening question " + code + " must be answered", Map.of("questionCode", code));
                }
                continue;
            }
            Object normalised = normalise(code, type, a, q);
            boolean ko = knockout(type, normalised, q);
            Map<String, Object> row = new LinkedHashMap<>();
            row.put("code", code);
            row.put("answer", normalised);
            row.put("knockout", ko);
            out.add(row);
            if (ko) {
                knocked.add(code);
            }
        }
        return new Evaluation(out, !knocked.isEmpty(), knocked);
    }

    @SuppressWarnings("unchecked")
    private static Object normalise(String code, String type, Object a, Map<String, Object> q) {
        switch (type) {
            case "YES_NO" -> {
                if (a instanceof Boolean b) {
                    return b;
                }
                String s = a.toString().strip().toLowerCase();
                if (List.of("true", "yes", "có", "co").contains(s)) {
                    return true;
                }
                if (List.of("false", "no", "không", "khong").contains(s)) {
                    return false;
                }
                throw invalid(code);
            }
            case "NUMBER" -> {
                try {
                    return new BigDecimal(a.toString().strip());
                } catch (NumberFormatException e) {
                    throw invalid(code);
                }
            }
            case "CHOICE" -> {
                String s = a.toString();
                Object options = q.get("options");
                if (options instanceof List<?> l && !l.isEmpty() && l.stream().map(String::valueOf)
                        .noneMatch(s::equals)) {
                    throw invalid(code);
                }
                return s;
            }
            default -> {
                String s = a.toString();
                if (s.length() > 2000) {
                    throw invalid(code);
                }
                return s;
            }
        }
    }

    private static boolean knockout(String type, Object answer, Map<String, Object> q) {
        Object ko = key(q, "knockout_answer", "knockoutAnswer");
        switch (type) {
            case "YES_NO", "CHOICE" -> {
                if (ko == null) {
                    return false;
                }
                List<?> values = ko instanceof List<?> l ? l : List.of(ko);
                return values.stream().anyMatch(v -> equal(type, v, answer));
            }
            case "NUMBER" -> {
                BigDecimal n = (BigDecimal) answer;
                Object minKey = key(q, "knockout_min", "knockoutMin");
                BigDecimal min = number(minKey != null ? minKey : ko);
                BigDecimal max = number(key(q, "knockout_max", "knockoutMax"));
                return (min != null && n.compareTo(min) < 0) || (max != null && n.compareTo(max) > 0);
            }
            default -> {
                return false;
            }
        }
    }

    private static boolean equal(String type, Object koValue, Object answer) {
        if ("YES_NO".equals(type)) {
            Boolean ko = koValue instanceof Boolean b ? b : yesNo(koValue.toString());
            return ko != null && ko.equals(answer);
        }
        return koValue.toString().equals(answer.toString());
    }

    private static Boolean yesNo(String value) {
        String s = value.strip().toLowerCase();
        if (List.of("true", "yes", "có", "co").contains(s)) {
            return true;
        }
        if (List.of("false", "no", "không", "khong").contains(s)) {
            return false;
        }
        return null;
    }

    private static Object key(Map<String, Object> q, String snake, String camel) {
        return q.get(snake) != null ? q.get(snake) : q.get(camel);
    }

    private static BigDecimal number(Object o) {
        if (o == null || o instanceof List<?> || o instanceof Map<?, ?>) {
            return null;
        }
        try {
            return new BigDecimal(o.toString());
        } catch (NumberFormatException e) {
            return null;
        }
    }

    private static ApiException invalid(String code) {
        return ApiException.unprocessable("invalid-screening-answer", "Invalid answer to " + code,
                Map.of("questionCode", code));
    }
}
