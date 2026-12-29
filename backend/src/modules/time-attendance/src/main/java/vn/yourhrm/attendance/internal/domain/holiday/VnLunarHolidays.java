package vn.yourhrm.attendance.internal.domain.holiday;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import vn.yourhrm.attendance.internal.domain.holiday.LunarCalendar.LunarDate;

/**
 * The lunar-based Vietnamese public holidays of a Gregorian year, as a <b>draft</b> (BR-ATT-002, BLLĐ 2019 Điều 112):
 * <ul>
 *   <li>Tết Âm lịch, 5 days around 1/1 âm lịch: {@code tetDaysBefore} days before it (the last days of tháng Chạp),
 *       the rest from 1/1 on. The law fixes only the number of days; the government decides the actual days each year
 *       (Điều 112(3)), so the split is a reviewer's choice, default 1 before + 4 from 1/1 [verify-legal];</li>
 *   <li>Giỗ Tổ Hùng Vương, 10/3 âm lịch (the regular month 3 when the year has a leap month 3).</li>
 * </ul>
 * Dates are converted in the Vietnamese calendar (UTC+7). Substitute days for a holiday on a weekly rest day are not
 * generated: they depend on each employee's own rest days (Điều 112(3), BR-ATT-003) and on the government notice.
 * Nothing here is released legal data (X5 / Q7 need legal sign-off).
 */
public final class VnLunarHolidays {

    public static final int TET_DAYS = 5;
    public static final int DEFAULT_TET_DAYS_BEFORE = 1;
    public static final String TET_CODE = "TET_AL";
    public static final String HUNG_KINGS_CODE = "HUNG_KINGS";
    static final String TET_REF = "BLLĐ 2019 Đ112(1)(b); ngày cụ thể theo thông báo hằng năm của Chính phủ"
            + " [verify-legal] (dự thảo sinh tự động)";
    static final String HUNG_KINGS_REF = "BLLĐ 2019 Đ112(1)(e) [verify-legal] (dự thảo sinh tự động)";

    /**
     * One generated public holiday (eligibility ALL, paid), with its lunar reference; P2C Dev3: the lunar month / day
     * are null on the solar days of a full-pack draft ({@link VnHolidayPack#draftLines}).
     */
    public record Line(LocalDate holidayDate, String holidayCode, String nameVi, String nameEn, Integer lunarMonth,
            Integer lunarDay, boolean lunarLeapMonth, String legalRef) {
    }

    private VnLunarHolidays() {
    }

    /** The draft lines of {@code year}, in date order. */
    public static List<Line> generate(int year, int tetDaysBefore) {
        if (tetDaysBefore < 0 || tetDaysBefore >= TET_DAYS) {
            throw new IllegalArgumentException("Tết days before the lunar new year are 0.." + (TET_DAYS - 1));
        }
        List<Line> out = new ArrayList<>();
        LocalDate tet = LunarCalendar.tet(year);
        for (int i = -tetDaysBefore; i < TET_DAYS - tetDaysBefore; i++) {
            LocalDate d = tet.plusDays(i);
            LunarDate l = LunarCalendar.toLunar(d);
            String lunar = l.day() + "/" + l.month() + (l.leap() ? " nhuận" : "");
            out.add(new Line(d, TET_CODE, "Tết Âm lịch (" + lunar + " âm lịch)",
                    "Lunar New Year (lunar " + l.day() + "/" + l.month() + (l.leap() ? " leap" : "") + ")",
                    l.month(), l.day(), l.leap(), TET_REF));
        }
        LocalDate hungKings = LunarCalendar.toSolar(10, 3, year, false);
        out.add(new Line(hungKings, HUNG_KINGS_CODE, "Giỗ Tổ Hùng Vương (10/3 âm lịch)",
                "Hung Kings Commemoration (lunar 10/3)", 3, 10, false, HUNG_KINGS_REF));
        return out;
    }
}
