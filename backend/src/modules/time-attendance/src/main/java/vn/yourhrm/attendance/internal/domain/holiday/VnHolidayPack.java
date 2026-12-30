package vn.yourhrm.attendance.internal.domain.holiday;

import java.time.DayOfWeek;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * The <b>draft</b> Vietnamese public-holiday pack of a year (BR-ATT-002, BLLĐ 2019 Điều 112(1)), in the shape of the
 * platform template rows {@code att.holiday_date} (sentinel tenant, {@code source = PLATFORM_TEMPLATE}):
 * <ul>
 *   <li>Tết Dương lịch 1/1;</li>
 *   <li>Tết Âm lịch, 5 days ({@link VnLunarHolidays}, default 1 day before 1/1 âm lịch + 4 from it);</li>
 *   <li>Giỗ Tổ Hùng Vương 10/3 âm lịch;</li>
 *   <li>Ngày Chiến thắng 30/4 and Quốc tế Lao động 1/5;</li>
 *   <li>Quốc khánh 2/9 and one adjacent day, before or after: the government picks it every year (Điều 112(1)(đ)).
 *       The draft takes the adjacent day by {@link #nationalDayAdjacent(int)} so that the two days join the weekend,
 *       which matches the notices of 2022–2025; the reviewer must replace it by the notice of the year.</li>
 * </ul>
 * Nothing here is a government decision: calendar-level substitute days (nghỉ bù) and swapped working days
 * (hoán đổi, P2) are <b>not</b> generated, and every line carries {@link #STATUS_DRAFT} and a {@code [verify-legal]}
 * legal reference (X5 / Q7: data is released only after legal review). Days for foreign employees (their national day,
 * BR-ATT-005) are tenant / nationality specific and not part of this pack.
 */
public final class VnHolidayPack {

    public static final String STATUS_DRAFT = "DRAFT";
    public static final String STATUS_APPROVED = "APPROVED";
    public static final String SOURCE_GENERATED = "YourHRM VnHolidayPack (LunarCalendar UTC+7), BLLĐ 2019 Đ112(1)";

    static final String NEW_YEAR_REF = "BLLĐ 2019 Đ112(1)(a) [verify-legal]";
    static final String VICTORY_REF = "BLLĐ 2019 Đ112(1)(c) [verify-legal]";
    static final String LABOUR_REF = "BLLĐ 2019 Đ112(1)(d) [verify-legal]";
    static final String NATIONAL_DAY_REF = "BLLĐ 2019 Đ112(1)(đ) [verify-legal]";
    static final String NATIONAL_DAY_ADJACENT_REF = "BLLĐ 2019 Đ112(1)(đ); ngày liền kề do Thủ tướng quyết định hằng"
            + " năm, dự thảo mặc định (liền với cuối tuần) [verify-legal]";

    /** One {@code att.holiday_date} row of the template, plus its release status and source. */
    public record Line(LocalDate holidayDate, String dayType, String holidayCode, String nameVi, String nameEn,
            Integer lunarMonth, Integer lunarDay, boolean lunarLeapMonth, LocalDate substituteForDate, boolean paid,
            String eligibility, String nationalityCode, String legalRef, String status, String source) {
    }

    private VnHolidayPack() {
    }

    /** The draft lines of {@code year} in date order (11 days). */
    public static List<Line> generate(int year, int tetDaysBefore) {
        List<Line> out = new ArrayList<>();
        out.add(fixed(LocalDate.of(year, 1, 1), "NEW_YEAR", "Tết Dương lịch", "New Year's Day", NEW_YEAR_REF));
        for (VnLunarHolidays.Line l : VnLunarHolidays.generate(year, tetDaysBefore)) {
            out.add(new Line(l.holidayDate(), "PUBLIC", l.holidayCode(), l.nameVi(), l.nameEn(), l.lunarMonth(),
                    l.lunarDay(), l.lunarLeapMonth(), null, true, "ALL", null, l.legalRef(), STATUS_DRAFT,
                    SOURCE_GENERATED));
        }
        out.add(fixed(LocalDate.of(year, 4, 30), "REUNIFICATION", "Ngày Chiến thắng (30/4)",
                "Reunification Day", VICTORY_REF));
        out.add(fixed(LocalDate.of(year, 5, 1), "LABOUR", "Ngày Quốc tế Lao động (1/5)",
                "International Labour Day", LABOUR_REF));
        out.add(fixed(LocalDate.of(year, 9, 2), "NATIONAL_DAY", "Quốc khánh (2/9)", "National Day",
                NATIONAL_DAY_REF));
        LocalDate adjacent = nationalDayAdjacent(year);
        out.add(fixed(adjacent, "NATIONAL_DAY", "Quốc khánh (ngày liền kề " + adjacent.getDayOfMonth() + "/9)",
                "National Day (adjacent day)", NATIONAL_DAY_ADJACENT_REF));
        out.sort(Comparator.comparing(Line::holidayDate));
        return List.copyOf(out);
    }

    /** The draft lines of the years {@code from}..{@code to} (inclusive). */
    public static List<Line> generate(int from, int to, int tetDaysBefore) {
        List<Line> out = new ArrayList<>();
        for (int y = from; y <= to; y++) {
            out.addAll(generate(y, tetDaysBefore));
        }
        return List.copyOf(out);
    }

    /**
     * Draft default for the day next to 2/9: the one that joins the two days to the weekend (Mon → 3/9, Tue → 1/9,
     * Thu → 3/9, Fri → 1/9, Sat → 1/9, Sun → 3/9); Wednesday has no such day and takes 3/9. Matches the notices of
     * 2022 (Fri, 1/9), 2023 (Sat, 1/9), 2024 (Mon, 3/9) and 2025 (Tue, 1/9). Not a legal rule.
     */
    public static LocalDate nationalDayAdjacent(int year) {
        LocalDate d = LocalDate.of(year, 9, 2);
        DayOfWeek w = d.getDayOfWeek();
        boolean before = w == DayOfWeek.TUESDAY || w == DayOfWeek.FRIDAY || w == DayOfWeek.SATURDAY;
        return before ? d.minusDays(1) : d.plusDays(1);
    }

    /**
     * P2C Dev3 (BR-ATT-002): the 11 days of the year as draft lines of a tenant calendar (generator {@code VN_PACK}):
     * the solar days carry no lunar reference. Still a draft for review, every line {@code [verify-legal]}.
     */
    public static List<VnLunarHolidays.Line> draftLines(int year, int tetDaysBefore) {
        return generate(year, tetDaysBefore).stream().map(l -> new VnLunarHolidays.Line(l.holidayDate(),
                l.holidayCode(), l.nameVi(), l.nameEn(), l.lunarMonth(), l.lunarDay(), l.lunarLeapMonth(),
                l.legalRef())).toList();
    }

    /** Structural checks of a pack; returns the problems (empty when valid). */
    public static List<String> validate(List<Line> lines) {
        List<String> out = new ArrayList<>();
        Set<String> keys = new HashSet<>();
        for (Line l : lines) {
            String key = l.holidayDate() + "/" + l.dayType() + "/" + l.eligibility() + "/" + l.nationalityCode();
            if (!keys.add(key)) {
                out.add(key + ": listed twice");
            }
            if (!Set.of("PUBLIC", "SUBSTITUTE").contains(l.dayType())) {
                out.add(key + ": a platform pack holds PUBLIC or SUBSTITUTE days only");
            }
            if (("SUBSTITUTE".equals(l.dayType())) != (l.substituteForDate() != null)) {
                out.add(key + ": substitute_for_date is set exactly on SUBSTITUTE days");
            }
            if ((l.lunarMonth() == null) != (l.lunarDay() == null)) {
                out.add(key + ": lunar month and day go together");
            }
            if (!Set.of(STATUS_DRAFT, STATUS_APPROVED).contains(l.status())) {
                out.add(key + ": status is DRAFT or APPROVED");
            }
            if (l.source() == null || l.source().isBlank()) {
                out.add(key + ": source is required");
            }
            if (l.legalRef() == null || l.legalRef().isBlank()) {
                out.add(key + ": legal_ref is required");
            }
            if (l.nameVi() == null || l.nameVi().isBlank()) {
                out.add(key + ": name_vi is required");
            }
        }
        return out;
    }

    private static Line fixed(LocalDate date, String code, String nameVi, String nameEn, String ref) {
        return new Line(date, "PUBLIC", code, nameVi, nameEn, null, null, false, null, true, "ALL", null, ref,
                STATUS_DRAFT, SOURCE_GENERATED);
    }
}
