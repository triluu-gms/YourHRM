package vn.yourhrm.attendance.internal.application.holiday;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import vn.yourhrm.attendance.internal.domain.holiday.VnHolidayPack;
import vn.yourhrm.attendance.internal.domain.holiday.VnLunarHolidays;
import vn.yourhrm.attendance.internal.domain.holiday.VnHolidayPack.Line;
import vn.yourhrm.shared.common.masterdata.ReleaseCsv;

/**
 * The release file of the platform VN holiday template (BR-ATT-002; X5 / Q7) and the SQL the platform release job runs
 * with the {@code yhrm_platform} role to load it into the sentinel-tenant template
 * ({@code att.holiday_calendar} source PLATFORM_TEMPLATE + {@code att.holiday_date}; 004_att v0.9 policy
 * {@code platform_global}). Tenants then copy / re-accept a year of it through the calendar API (US-ATT-002).
 *
 * <p>File: {@link ReleaseCsv} with the columns {@link #COLUMNS} (the {@code att.holiday_date} columns plus
 * {@code status} and {@code source}). {@link #upsertSql} refuses a file with DRAFT rows unless {@code allowDraft}
 * (dev / test only): a draft pack is never released.
 */
public final class HolidayPackRelease {

    public static final List<String> COLUMNS = List.of("holiday_date", "day_type", "holiday_code", "name_vi", "name_en",
            "lunar_month", "lunar_day", "is_lunar_leap_month", "substitute_for_date", "is_paid", "eligibility",
            "nationality_code", "legal_ref", "status", "source");

    /** Template calendar code of the national pack. */
    public static final String VN_TEMPLATE_CODE = "VN_PUBLIC_HOLIDAYS";

    private HolidayPackRelease() {
    }

    public static String toCsv(Map<String, String> metadata, List<Line> lines) {
        List<List<Object>> rows = new ArrayList<>();
        for (Line l : lines) {
            List<Object> r = new ArrayList<>();
            r.add(l.holidayDate());
            r.add(l.dayType());
            r.add(l.holidayCode());
            r.add(l.nameVi());
            r.add(l.nameEn());
            r.add(l.lunarMonth());
            r.add(l.lunarDay());
            r.add(l.lunarLeapMonth());
            r.add(l.substituteForDate());
            r.add(l.paid());
            r.add(l.eligibility());
            r.add(l.nationalityCode());
            r.add(l.legalRef());
            r.add(l.status());
            r.add(l.source());
            rows.add(r);
        }
        return ReleaseCsv.write(metadata, COLUMNS, rows);
    }

    public static List<Line> parse(ReleaseCsv csv) {
        if (!csv.header().containsAll(COLUMNS)) {
            List<String> missing = new ArrayList<>(COLUMNS);
            missing.removeAll(csv.header());
            throw new IllegalArgumentException("Holiday pack file misses the columns " + missing);
        }
        List<Line> out = new ArrayList<>();
        for (Map<String, String> r : csv.rows()) {
            out.add(new Line(LocalDate.parse(r.get("holiday_date")), r.get("day_type"), r.get("holiday_code"),
                    r.get("name_vi"), r.get("name_en"), integer(r.get("lunar_month")), integer(r.get("lunar_day")),
                    Boolean.parseBoolean(r.get("is_lunar_leap_month")),
                    r.get("substitute_for_date") == null ? null : LocalDate.parse(r.get("substitute_for_date")),
                    r.get("is_paid") == null || Boolean.parseBoolean(r.get("is_paid")),
                    r.get("eligibility") == null ? "ALL" : r.get("eligibility"), r.get("nationality_code"),
                    r.get("legal_ref"), r.get("status"), r.get("source")));
        }
        return out;
    }

    /**
     * SQL that creates the template calendar {@code templateCode} when missing and upserts the lines (key
     * {@code holiday_date_uq}). Template dates absent from the file are left alone: cancelling one is an explicit
     * release decision. Refused when the file is invalid, or holds DRAFT rows and {@code allowDraft} is false.
     */
    public static String upsertSql(String templateCode, String nameVi, String nameEn, List<Line> lines,
            boolean allowDraft) {
        List<String> problems = VnHolidayPack.validate(lines);
        if (!problems.isEmpty()) {
            throw new IllegalArgumentException("Invalid holiday pack: " + problems);
        }
        long drafts = lines.stream().filter(l -> !VnHolidayPack.STATUS_APPROVED.equals(l.status())).count();
        if (drafts > 0 && !allowDraft) {
            throw new IllegalStateException(drafts + " holiday rows are not APPROVED (legal sign-off, X5 / Q7);"
                    + " a draft pack is never released");
        }
        String values = lines.stream().map(l -> "(%s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s, %s)".formatted(
                        date(l.holidayDate()), lit(l.dayType()), lit(l.holidayCode()), lit(l.nameVi()),
                        lit(l.nameEn()), l.lunarMonth() == null ? "null::smallint" : l.lunarMonth() + "::smallint",
                        l.lunarDay() == null ? "null::smallint" : l.lunarDay() + "::smallint", l.lunarLeapMonth(),
                        date(l.substituteForDate()), l.paid(), lit(l.eligibility()),
                        l.nationalityCode() == null ? "null::char(2)" : lit(l.nationalityCode()) + "::char(2)",
                        lit(l.legalRef())))
                .collect(Collectors.joining(",\n  "));
        return """
                insert into att.holiday_calendar (tenant_id, code, name_vi, name_en, country_code, source)
                values (sys.global_tenant_id(), %1$s, %2$s, %3$s, 'VN', 'PLATFORM_TEMPLATE')
                on conflict (tenant_id, code) do update set name_vi = excluded.name_vi, name_en = excluded.name_en;
                insert into att.holiday_date (tenant_id, calendar_id, holiday_date, day_type, holiday_code, name_vi,
                       name_en, lunar_month, lunar_day, is_lunar_leap_month, substitute_for_date, is_paid, eligibility,
                       nationality_code, legal_ref)
                select sys.global_tenant_id(), c.id, v.*
                  from att.holiday_calendar c,
                       (values
                  %4$s) as v
                 where c.tenant_id = sys.global_tenant_id() and c.code = %1$s
                on conflict on constraint holiday_date_uq do update set holiday_code = excluded.holiday_code,
                       name_vi = excluded.name_vi, name_en = excluded.name_en, lunar_month = excluded.lunar_month,
                       lunar_day = excluded.lunar_day, is_lunar_leap_month = excluded.is_lunar_leap_month,
                       is_paid = excluded.is_paid, legal_ref = excluded.legal_ref, status = 'ACTIVE';
                """.formatted(lit(templateCode), lit(nameVi), lit(nameEn), values);
    }

    /** Metadata header of a generated draft file. */
    public static Map<String, String> draftMetadata(int from, int to, int tetDaysBefore) {
        Map<String, String> m = new LinkedHashMap<>();
        m.put("title", "Lịch nghỉ lễ Việt Nam " + from + "-" + to + " (dự thảo)");
        m.put("status", "DRAFT [verify-legal] - chưa được pháp lý ký duyệt, KHÔNG phát hành (X5/Q7)");
        m.put("source", VnHolidayPack.SOURCE_GENERATED + "; Tết = " + tetDaysBefore + " ngày trước 1/1 âm lịch + "
                + (VnLunarHolidays.TET_DAYS - tetDaysBefore) + " ngày từ 1/1");
        m.put("todo", "Nghỉ bù / hoán đổi theo thông báo hằng năm của Chính phủ chưa có (không tự suy đoán);"
                + " ngày liền kề 2/9 và cách chia 5 ngày Tết là mặc định dự thảo");
        m.put("generator", "HolidayPackReleaseTest (regenerate: -Dyhrm.release-data.regenerate=true)");
        return m;
    }

    private static Integer integer(String s) {
        return s == null ? null : Integer.valueOf(s);
    }

    private static String date(LocalDate d) {
        return d == null ? "null::date" : "date '" + d + "'";
    }

    private static String lit(String s) {
        return s == null ? "null" : "'" + s.replace("'", "''") + "'";
    }
}
