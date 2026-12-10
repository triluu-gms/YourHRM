package vn.yourhrm.shared.common.i18n;

import java.text.Collator;
import java.text.Normalizer;
import java.util.Comparator;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Vietnamese text helpers for every module (US-SAAS-055, NFR-SAAS-013): accent-insensitive search keys (đ → d,
 * diacritics removed, lower case) and a Vietnamese collation order for sorted lists.
 */
public final class VietnameseText {

    public static final Locale VI = Locale.of("vi", "VN");
    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    private VietnameseText() {
    }

    /** "Nguyễn Văn Đức" → "nguyen van duc": compare a search term with a name ignoring accents and case. */
    public static String fold(String s) {
        if (s == null) {
            return null;
        }
        String d = Normalizer.normalize(s.replace('đ', 'd').replace('Đ', 'D'), Normalizer.Form.NFD);
        return MARKS.matcher(d).replaceAll("").toLowerCase(Locale.ROOT).strip();
    }

    /** True when {@code text} contains {@code term}, ignoring accents and case. */
    public static boolean matches(String text, String term) {
        return text != null && term != null && fold(text).contains(fold(term));
    }

    /** Vietnamese alphabetical order (a ă â b c d đ e ê ...), tones as secondary differences. */
    public static Comparator<String> collator() {
        Collator c = Collator.getInstance(VI);
        c.setStrength(Collator.SECONDARY);
        return Comparator.nullsLast(c::compare);
    }
}
