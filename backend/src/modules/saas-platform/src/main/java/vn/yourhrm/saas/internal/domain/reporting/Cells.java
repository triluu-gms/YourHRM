package vn.yourhrm.saas.internal.domain.reporting;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.OffsetDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import vn.yourhrm.saas.api.ReportDefinition.ColumnType;

/**
 * Display text of report cells, the same in every format (US-SAAS-048): dates {@code dd/MM/yyyy}, times in Vietnam
 * time, booleans Có / Không (Yes / No), money and decimals with the Vietnamese grouping ({@code 18.450.000},
 * decimal comma) for PDF and plain digits for machine formats. Exact: BigDecimal only, never a double.
 */
public final class Cells {

    public static final ZoneId VIETNAM = ZoneId.of("Asia/Ho_Chi_Minh");
    private static final DateTimeFormatter DATE = DateTimeFormatter.ofPattern("dd/MM/yyyy");
    private static final DateTimeFormatter TIME = DateTimeFormatter.ofPattern("dd/MM/yyyy HH:mm");
    /** Shown instead of a masked value. */
    public static final String MASKED = "••••";

    private Cells() {
    }

    /** Text of a value; {@code grouped}: VN thousands grouping for numbers (people-facing PDF). */
    public static String text(Object v, ColumnType type, boolean english, boolean grouped) {
        if (v == null) {
            return "";
        }
        return switch (v) {
            case LocalDate d -> DATE.format(d);
            case Instant i -> TIME.format(LocalDateTime.ofInstant(i, VIETNAM));
            case OffsetDateTime o -> TIME.format(o.atZoneSameInstant(VIETNAM));
            case LocalDateTime t -> TIME.format(t);
            case Boolean b -> b ? (english ? "Yes" : "Có") : (english ? "No" : "Không");
            case BigDecimal d -> grouped ? group(d) : d.toPlainString();
            case Long l -> grouped ? group(BigDecimal.valueOf(l)) : l.toString();
            case Integer i -> grouped ? group(BigDecimal.valueOf(i)) : i.toString();
            case Short s -> s.toString();
            default -> v.toString();
        };
    }

    /** The exact decimal of a numeric value, or null when it is not a number type we write as a number. */
    public static BigDecimal number(Object v) {
        return switch (v) {
            case BigDecimal d -> d;
            case Long l -> BigDecimal.valueOf(l);
            case Integer i -> BigDecimal.valueOf(i);
            case Short s -> BigDecimal.valueOf(s);
            case null, default -> null;
        };
    }

    /** {@code 18450000.5} → {@code 18.450.000,5}. */
    public static String group(BigDecimal d) {
        String plain = d.stripTrailingZeros().toPlainString();
        boolean negative = plain.startsWith("-");
        if (negative) {
            plain = plain.substring(1);
        }
        int dot = plain.indexOf('.');
        String intPart = dot < 0 ? plain : plain.substring(0, dot);
        String frac = dot < 0 ? "" : plain.substring(dot + 1);
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < intPart.length(); i++) {
            if (i > 0 && (intPart.length() - i) % 3 == 0) {
                sb.append('.');
            }
            sb.append(intPart.charAt(i));
        }
        return (negative ? "-" : "") + sb + (frac.isEmpty() ? "" : "," + frac);
    }

    /** RFC 4180 quoting; a leading = + - @ (or tab / CR) would make a spreadsheet run the cell as a formula. */
    public static String csv(String v) {
        if (v == null || v.isEmpty()) {
            return "";
        }
        String s = "=+-@\t\r".indexOf(v.charAt(0)) >= 0 && !isNumber(v) ? "'" + v : v;
        if (s.indexOf(',') >= 0 || s.indexOf('"') >= 0 || s.indexOf('\n') >= 0 || s.indexOf('\r') >= 0) {
            return '"' + s.replace("\"", "\"\"") + '"';
        }
        return s;
    }

    private static boolean isNumber(String v) {
        return v.matches("-?\\d+(\\.\\d+)?");
    }
}
