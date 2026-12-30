package vn.yourhrm.recruitment.internal.candidate;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.time.format.DateTimeFormatter;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.regex.Matcher;
import java.util.regex.Pattern;
import org.springframework.stereotype.Component;
import vn.yourhrm.shared.common.i18n.VietnameseText;

/**
 * Development / default {@link CvParser}: no external call, reads plain-text CVs only (PDF, DOC/DOCX and OCR need a
 * real connector, GAP-052). Finds an e-mail, a VN phone number, a birth date (dd/MM/yyyy), the name (the first line
 * that is not a heading or a contact) and known skills / languages. Confidences are fixed heuristics.
 */
@Component
class StubCvParser implements CvParser {

    private static final Pattern EMAIL = Pattern.compile("[\\w.+-]+@[\\w-]+(\\.[\\w-]+)+");
    private static final Pattern PHONE = Pattern.compile("(\\+84|0)[\\s.]?\\d{2,3}[\\s.]?\\d{3}[\\s.]?\\d{3,4}");
    private static final Pattern NAME_LABEL = Pattern.compile("(?iu)^\\s*(họ và tên|họ tên|full name|name)\\s*:\\s*(.+)$",
            Pattern.MULTILINE);
    private static final Pattern DOB =Pattern.compile("\\b(\\d{1,2}/\\d{1,2}/\\d{4})\\b");
    private static final Set<String> SKILLS = Set.of("java", "sql", "python", "javascript", "typescript", "react",
            "spring", "excel", "kế toán", "marketing", "sales", "docker", "kubernetes", "go", "c#", "php", "tiếng anh");
    private static final Set<String> LANGUAGES = Set.of("tiếng anh", "english", "tiếng nhật", "japanese", "tiếng hàn",
            "korean", "tiếng trung", "chinese");

    @Override
    public String name() {
        return "stub";
    }

    @Override
    public ParsedCv parse(String fileName, String mediaType, byte[] content) {
        boolean text = (mediaType != null && mediaType.startsWith("text/"))
                || (fileName != null && fileName.toLowerCase(Locale.ROOT).endsWith(".txt"));
        if (!text || content == null) {
            return new ParsedCv("FAILED", "unsupported-format", null, null, null, null, List.of(), List.of(),
                    Map.of(), BigDecimal.ZERO);
        }
        String s = new String(content, StandardCharsets.UTF_8);
        Map<String, BigDecimal> conf = new LinkedHashMap<>();
        String email = first(EMAIL.matcher(s));
        if (email != null) {
            conf.put("email", new BigDecimal("0.95"));
        }
        String phone = first(PHONE.matcher(s));
        if (phone != null) {
            conf.put("phone", new BigDecimal("0.85"));
        }
        LocalDate dob = null;
        String d = first(DOB.matcher(s));
        if (d != null) {
            try {
                dob = LocalDate.parse(d, DateTimeFormatter.ofPattern("d/M/yyyy"));
                conf.put("birthDate", new BigDecimal("0.70"));
            } catch (DateTimeParseException e) {
                dob = null;
            }
        }
        String name = null;
        Matcher labelled = NAME_LABEL.matcher(s);
        if (labelled.find()) {
            name = labelled.group(2).strip();
            conf.put("fullName", new BigDecimal("0.80"));
        } else {
            for (String line : s.split("\\R")) {
                String l = line.strip();
                if (l.isEmpty() || EMAIL.matcher(l).find() || PHONE.matcher(l).find() || l.length() > 60
                        || l.contains(":") || l.matches("(?iu)^(cv|curriculum vitae|sơ yếu lý lịch|hồ sơ).*")) {
                    continue;
                }
                name = l;
                conf.put("fullName", new BigDecimal("0.50"));
                break;
            }
        }
        String folded = VietnameseText.fold(s);
        List<String> skills = new ArrayList<>();
        SKILLS.stream().sorted().filter(k -> contains(folded, k)).forEach(skills::add);
        List<String> langs = new ArrayList<>();
        LANGUAGES.stream().sorted().filter(k -> contains(folded, k)).forEach(langs::add);
        if (!skills.isEmpty()) {
            conf.put("skills", new BigDecimal("0.50"));
        }
        BigDecimal overall = conf.isEmpty() ? BigDecimal.ZERO
                : conf.values().stream().reduce(BigDecimal.ZERO, BigDecimal::add)
                        .divide(BigDecimal.valueOf(conf.size()), 4, java.math.RoundingMode.HALF_UP);
        return new ParsedCv("PARSED", null, name, email, phone, dob, skills, langs, conf, overall);
    }

    private static boolean contains(String folded, String keyword) {
        String k = VietnameseText.fold(keyword);
        return Pattern.compile("(^|[^\\p{L}\\p{N}#])" + Pattern.quote(k) + "($|[^\\p{L}\\p{N}#])").matcher(folded)
                .find();
    }

    private static String first(Matcher m) {
        return m.find() ? m.group().strip() : null;
    }
}
