package vn.yourhrm.payroll.internal.domain.i18n;

import java.math.BigDecimal;
import java.math.RoundingMode;

/**
 * VND amounts for people (US-PAY-114, NFR-PAY-011): "." as the thousands separator, no decimal part
 * ({@code 18450000} → {@code 18.450.000}, {@code -1500} → {@code -1.500}). The value is rounded half-up to whole dong
 * for display only; stored amounts and machine files (bank, ERP CSV) keep their own format. Independent of the JVM
 * locale.
 */
public final class VndFormat {

    private VndFormat() {
    }

    /** The amount for display; {@code null} → empty string. */
    public static String format(BigDecimal amount) {
        if (amount == null) {
            return "";
        }
        BigDecimal whole = amount.setScale(0, RoundingMode.HALF_UP);
        String digits = whole.abs().toPlainString();
        StringBuilder sb = new StringBuilder(digits.length() + digits.length() / 3 + 1);
        int lead = digits.length() % 3;
        for (int i = 0; i < digits.length(); i++) {
            if (i > 0 && (i - lead) % 3 == 0) {
                sb.append('.');
            }
            sb.append(digits.charAt(i));
        }
        return whole.signum() < 0 ? "-" + sb : sb.toString();
    }

    /** The amount followed by the currency for documents: {@code 18.450.000 ₫} ({@code VND} in English). */
    public static String withCurrency(BigDecimal amount, String lang) {
        return format(amount) + ("en".equals(lang) ? " VND" : " ₫");
    }
}
