package vn.yourhrm.payroll.internal.domain.i18n;

import java.text.Normalizer;
import java.util.regex.Pattern;

/**
 * The diacritics rule of payroll outputs (US-PAY-114, NFR-PAY-011): screens, payslips, PDF and XLSX keep Vietnamese
 * diacritics (UTF-8); outputs whose receiver cannot carry them (bank files configured {@code diacritics:false},
 * US-ASCII / fixed-width exports, SMS) strip them: {@code đ/Đ} → {@code d/D}, combining marks removed after NFD
 * ({@code Nguyễn Văn Đức} → {@code Nguyen Van Duc}).
 */
public final class VietnameseText {

    private static final Pattern MARKS = Pattern.compile("\\p{M}+");

    private VietnameseText() {
    }

    /** {@code text} without Vietnamese diacritics; {@code null} stays {@code null}. */
    public static String strip(String text) {
        if (text == null) {
            return null;
        }
        String s = text.replace('đ', 'd').replace('Đ', 'D');
        return Normalizer.normalize(MARKS.matcher(Normalizer.normalize(s, Normalizer.Form.NFD)).replaceAll(""),
                Normalizer.Form.NFC);
    }

    /** Applies the rule of an output: kept when {@code diacritics} is true, else stripped. */
    public static String forOutput(String text, boolean diacritics) {
        return diacritics ? text : strip(text);
    }
}
