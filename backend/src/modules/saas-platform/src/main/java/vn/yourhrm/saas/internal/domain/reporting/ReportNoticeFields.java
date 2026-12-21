package vn.yourhrm.saas.internal.domain.reporting;

import java.time.LocalDate;
import java.util.Map;

/**
 * What a "report ready" notice may say about the file (D-dev2-15): the report's name and the data period, never a
 * figure or a person's name. The period comes from the export's parameters ({@code period}, {@code year} +
 * {@code month}, {@code fromDate} / {@code toDate}, {@code asOf}); a report without one shows its run date.
 */
public final class ReportNoticeFields {

    private ReportNoticeFields() {
    }

    public static String period(Map<String, ?> params, LocalDate runDate) {
        Map<String, ?> p = params == null ? Map.of() : params;
        String period = text(p.get("period"));
        if (period != null) {
            return period;
        }
        String year = text(p.get("year"));
        String month = text(p.get("month"));
        if (year != null && month != null) {
            return year + "-" + (month.length() == 1 ? "0" + month : month);
        }
        String from = text(p.containsKey("fromDate") ? p.get("fromDate") : p.get("from"));
        String to = text(p.containsKey("toDate") ? p.get("toDate") : p.get("to"));
        if (from != null || to != null) {
            return (from == null ? "…" : from) + " – " + (to == null ? "…" : to);
        }
        if (year != null) {
            return year;
        }
        String asOf = text(p.get("asOf"));
        return asOf != null ? asOf : runDate.toString();
    }

    /** A plain value only (a code, a date, a number): anything longer or structured is not shown. */
    private static String text(Object v) {
        if (v == null || v instanceof Map || v instanceof Iterable) {
            return null;
        }
        String s = v.toString().strip();
        return s.isEmpty() || s.length() > 30 ? null : s;
    }
}
