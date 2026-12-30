package vn.yourhrm.recruitment.internal.opening;

import java.text.Normalizer;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.recruitment.internal.plan.PlanningCatalogues;

/**
 * BR-REC-018 (Labour Code 2019 Art. 8, Employment Law 2025 [verify-legal]): warns when the title, JD or requirements of
 * an opening contain a keyword of the tenant's list ({@code rec.discriminatory_keywords}; default
 * {@link PlanningCatalogues#DEFAULT_KEYWORDS}). Matching is case-insensitive on whole words / phrases. A warning, never
 * a block: the recruiter acknowledges it to publish (no automated decision, BR-REC-026 spirit).
 */
@Component
public class ContentChecker {

    /** One hit: the field, the keyword and the text around it. */
    public record Finding(String field, String keyword, String excerpt) {
    }

    private final Settings settings;
    private final JsonMapper json;

    ContentChecker(Settings settings, JsonMapper json) {
        this.settings = settings;
        this.json = json;
    }

    public List<Finding> check(Map<String, String> fields, LocalDate asOf) {
        List<String> keywords = keywords(asOf);
        List<Finding> out = new ArrayList<>();
        for (Map.Entry<String, String> f : fields.entrySet()) {
            if (f.getValue() == null || f.getValue().isBlank()) {
                continue;
            }
            String text = norm(f.getValue());
            for (String k : keywords) {
                String key = norm(k);
                int at = indexOfWord(text, key);
                if (at >= 0) {
                    int from = Math.max(0, at - 30);
                    int to = Math.min(text.length(), at + key.length() + 30);
                    out.add(new Finding(f.getKey(), k, text.substring(from, to).strip()));
                }
            }
        }
        return out;
    }

    /** Convenience: the fields of an opening. */
    public List<Finding> check(String titleVi, String titleEn, String jdVi, String jdEn, String requirements,
            LocalDate asOf) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("titleVi", titleVi);
        m.put("titleEn", titleEn);
        m.put("jdVi", jdVi);
        m.put("jdEn", jdEn);
        m.put("requirements", requirements);
        return check(m, asOf);
    }

    List<String> keywords(LocalDate asOf) {
        try {
            Object v = settings.value(PlanningCatalogues.SETTING_DISCRIMINATORY_KEYWORDS, Settings.Scope.tenant(),
                    asOf);
            if (v instanceof Collection<?> c) {
                return c.stream().map(String::valueOf).filter(s -> !s.isBlank()).toList();
            }
            if (v instanceof String s && s.strip().startsWith("[")) {
                return json.readValue(s, new TypeReference<List<String>>() { });
            }
            if (v != null && v.toString().strip().startsWith("[")) {
                return json.readValue(v.toString(), new TypeReference<List<String>>() { });
            }
        } catch (RuntimeException e) {
            // fall back to the default list
        }
        return PlanningCatalogues.DEFAULT_KEYWORDS;
    }

    /** Lower case, NFC (Vietnamese diacritics kept: "nữ" is not "nu"). */
    static String norm(String s) {
        return Normalizer.normalize(s, Normalizer.Form.NFC).toLowerCase(Locale.ROOT);
    }

    /** First occurrence of {@code word} not glued to a letter or digit on either side. */
    static int indexOfWord(String text, String word) {
        if (word.isEmpty()) {
            return -1;
        }
        int from = 0;
        while (true) {
            int i = text.indexOf(word, from);
            if (i < 0) {
                return -1;
            }
            int end = i + word.length();
            boolean leftOk = i == 0 || !Character.isLetterOrDigit(text.charAt(i - 1));
            boolean rightOk = end >= text.length() || !Character.isLetterOrDigit(text.charAt(end));
            if (leftOk && rightOk) {
                return i;
            }
            from = i + 1;
        }
    }
}
