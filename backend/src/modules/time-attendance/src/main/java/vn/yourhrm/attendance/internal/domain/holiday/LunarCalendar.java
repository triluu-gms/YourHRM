package vn.yourhrm.attendance.internal.domain.holiday;

import java.time.LocalDate;
import java.util.OptionalInt;

/**
 * Vietnamese lunisolar calendar (âm lịch) ↔ Gregorian conversion (BR-ATT-002): months start on the day of the
 * astronomical new moon and the leap month is the first month without a major solar term, both reckoned in the
 * calendar's time zone. Vietnam uses UTC+7 ({@link #VN_UTC_OFFSET}); China uses UTC+8, which is why some years differ
 * (e.g. Tết 1985 is 21 January in Vietnam and 20 February in China).
 *
 * <p>The astronomical part follows the public-domain algorithm of Hồ Ngọc Đức ("Âm lịch Việt Nam", after Meeus,
 * <i>Astronomical Algorithms</i>): mean new moon with the main periodic terms, ΔT correction, and the Sun's apparent
 * longitude to the nearest 30° (solar terms). Accurate for 1800–2199, which covers every date the product handles.
 * Pure and deterministic; no I/O.
 *
 * <p>The result is a <b>computation</b>, not released legal data: the official holiday days (which Tết days are off,
 * substitute days) are fixed by the government each year and need legal review (X5 / Q7).
 */
public final class LunarCalendar {

    /** Hours east of UTC of the Vietnamese lunar calendar. */
    public static final int VN_UTC_OFFSET = 7;

    /** Supported Gregorian / lunar years. */
    public static final int MIN_YEAR = 1800;
    public static final int MAX_YEAR = 2199;

    /** A lunar date: day 1–30, month 1–12 (12 = tháng Chạp), lunar year, and whether the month is the leap month. */
    public record LunarDate(int day, int month, int year, boolean leap) {
    }

    private LunarCalendar() {
    }

    // ------------------------------------------------------------------------------------------------ public API

    /** The Gregorian date of a lunar date in the calendar of {@code utcOffset}; refused when it does not exist. */
    public static LocalDate toSolar(int lunarDay, int lunarMonth, int lunarYear, boolean leap, int utcOffset) {
        checkYear(lunarYear);
        if (lunarMonth < 1 || lunarMonth > 12 || lunarDay < 1 || lunarDay > 30) {
            throw new IllegalArgumentException("The lunar month is 1-12 and the lunar day 1-30");
        }
        int a11;
        int b11;
        if (lunarMonth < 11) {
            a11 = lunarMonth11(lunarYear - 1, utcOffset);
            b11 = lunarMonth11(lunarYear, utcOffset);
        } else {
            a11 = lunarMonth11(lunarYear, utcOffset);
            b11 = lunarMonth11(lunarYear + 1, utcOffset);
        }
        int k = (int) Math.floor(0.5 + (a11 - 2415021.076998695) / 29.530588853);
        int off = lunarMonth - 11;
        if (off < 0) {
            off += 12;
        }
        if (b11 - a11 > 365) {
            int leapOff = leapMonthOffset(a11, utcOffset);
            int leapMonth = leapOff - 2;
            if (leapMonth < 0) {
                leapMonth += 12;
            }
            if (leap && lunarMonth != leapMonth) {
                throw new IllegalArgumentException("Lunar year " + lunarYear + " has no leap month " + lunarMonth);
            }
            if (leap || off >= leapOff) {
                off += 1;
            }
        } else if (leap) {
            throw new IllegalArgumentException("Lunar year " + lunarYear + " has no leap month");
        }
        int monthStart = newMoonDay(k + off, utcOffset);
        LocalDate solar = fromJulianDay(monthStart + lunarDay - 1);
        LunarDate back = toLunar(solar, utcOffset);
        if (back.day() != lunarDay || back.month() != lunarMonth || back.leap() != leap) {
            throw new IllegalArgumentException("Lunar month " + lunarMonth + (leap ? " (leap)" : "") + " of "
                    + lunarYear + " has fewer than " + lunarDay + " days");
        }
        return solar;
    }

    /** The Vietnamese (UTC+7) Gregorian date of a lunar date. */
    public static LocalDate toSolar(int lunarDay, int lunarMonth, int lunarYear, boolean leap) {
        return toSolar(lunarDay, lunarMonth, lunarYear, leap, VN_UTC_OFFSET);
    }

    /** The lunar date of a Gregorian date in the calendar of {@code utcOffset}. */
    public static LunarDate toLunar(LocalDate date, int utcOffset) {
        checkYear(date.getYear());
        int dayNumber = julianDay(date);
        int k = (int) Math.floor((dayNumber - 2415021.076998695) / 29.530588853);
        // the new moon on or before the day (the mean-lunation estimate of k can be one off near a new moon)
        int monthStart = newMoonDay(k, utcOffset);
        while (monthStart > dayNumber) {
            monthStart = newMoonDay(--k, utcOffset);
        }
        while (newMoonDay(k + 1, utcOffset) <= dayNumber) {
            monthStart = newMoonDay(++k, utcOffset);
        }
        int yy = date.getYear();
        int a11 = lunarMonth11(yy, utcOffset);
        int b11 = a11;
        int lunarYear;
        if (a11 >= monthStart) {
            lunarYear = yy;
            a11 = lunarMonth11(yy - 1, utcOffset);
        } else {
            lunarYear = yy + 1;
            b11 = lunarMonth11(yy + 1, utcOffset);
        }
        int lunarDay = dayNumber - monthStart + 1;
        int diff = (int) Math.floor((monthStart - a11) / 29.0);
        boolean leap = false;
        int lunarMonth = diff + 11;
        if (b11 - a11 > 365) {
            int leapMonthDiff = leapMonthOffset(a11, utcOffset);
            if (diff >= leapMonthDiff) {
                lunarMonth = diff + 10;
                if (diff == leapMonthDiff) {
                    leap = true;
                }
            }
        }
        if (lunarMonth > 12) {
            lunarMonth -= 12;
        }
        if (lunarMonth >= 11 && diff < 4) {
            lunarYear -= 1;
        }
        return new LunarDate(lunarDay, lunarMonth, lunarYear, leap);
    }

    /** The Vietnamese (UTC+7) lunar date of a Gregorian date. */
    public static LunarDate toLunar(LocalDate date) {
        return toLunar(date, VN_UTC_OFFSET);
    }

    /** Tết Nguyên Đán (1/1 âm lịch) of the lunar year starting in Gregorian year {@code year}, Vietnam. */
    public static LocalDate tet(int year) {
        return toSolar(1, 1, year, false, VN_UTC_OFFSET);
    }

    /** The leap month (1–12) of a lunar year in the calendar of {@code utcOffset}, if it has one. */
    public static OptionalInt leapMonth(int lunarYear, int utcOffset) {
        checkYear(lunarYear);
        // the leap month lies between 11/(Y-1) and 11/(Y); months 11 and 12 of Y-1 belong to the previous lunar year
        int a11 = lunarMonth11(lunarYear - 1, utcOffset);
        int b11 = lunarMonth11(lunarYear, utcOffset);
        if (b11 - a11 <= 365) {
            return OptionalInt.empty();
        }
        int leapMonth = leapMonthOffset(a11, utcOffset) - 2;
        if (leapMonth < 0) {
            leapMonth += 12;
        }
        // a leap 11 or 12 at the end of this window belongs to lunar year Y-1's numbering
        return leapMonth >= 11 || leapMonth == 0 ? OptionalInt.empty() : OptionalInt.of(leapMonth);
    }

    // ------------------------------------------------------------------------------------------- astronomy

    private static void checkYear(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw new IllegalArgumentException("The year must be between " + MIN_YEAR + " and " + MAX_YEAR);
        }
    }

    /** Julian day number of a Gregorian date. */
    static int julianDay(LocalDate d) {
        int a = (14 - d.getMonthValue()) / 12;
        int y = d.getYear() + 4800 - a;
        int m = d.getMonthValue() + 12 * a - 3;
        return d.getDayOfMonth() + (153 * m + 2) / 5 + 365 * y + y / 4 - y / 100 + y / 400 - 32045;
    }

    static LocalDate fromJulianDay(int jd) {
        int a = jd + 32044;
        int b = (4 * a + 3) / 146097;
        int c = a - b * 146097 / 4;
        int d = (4 * c + 3) / 1461;
        int e = c - 1461 * d / 4;
        int m = (5 * e + 2) / 153;
        int day = e - (153 * m + 2) / 5 + 1;
        int month = m + 3 - 12 * (m / 10);
        int year = b * 100 + d - 4800 + m / 10;
        return LocalDate.of(year, month, day);
    }

    /** Julian day (fractional, UT) of the k-th new moon after 1900-01-01 (Meeus ch. 49, main terms). */
    static double newMoon(int k) {
        double t = k / 1236.85;
        double t2 = t * t;
        double t3 = t2 * t;
        double dr = Math.PI / 180;
        double jd1 = 2415020.75933 + 29.53058868 * k + 0.0001178 * t2 - 0.000000155 * t3;
        jd1 += 0.00033 * Math.sin((166.56 + 132.87 * t - 0.009173 * t2) * dr);
        double m = 359.2242 + 29.10535608 * k - 0.0000333 * t2 - 0.00000347 * t3;
        double mpr = 306.0253 + 385.81691806 * k + 0.0107306 * t2 + 0.00001236 * t3;
        double f = 21.2964 + 390.67050646 * k - 0.0016528 * t2 - 0.00000239 * t3;
        double c1 = (0.1734 - 0.000393 * t) * Math.sin(m * dr) + 0.0021 * Math.sin(2 * dr * m);
        c1 = c1 - 0.4068 * Math.sin(mpr * dr) + 0.0161 * Math.sin(dr * 2 * mpr);
        c1 = c1 - 0.0004 * Math.sin(dr * 3 * mpr);
        c1 = c1 + 0.0104 * Math.sin(dr * 2 * f) - 0.0051 * Math.sin(dr * (m + mpr));
        c1 = c1 - 0.0074 * Math.sin(dr * (m - mpr)) + 0.0004 * Math.sin(dr * (2 * f + m));
        c1 = c1 - 0.0004 * Math.sin(dr * (2 * f - m)) - 0.0006 * Math.sin(dr * (2 * f + mpr));
        c1 = c1 + 0.0010 * Math.sin(dr * (2 * f - mpr)) + 0.0005 * Math.sin(dr * (2 * mpr + m));
        double deltat;
        if (t < -11) {
            deltat = 0.001 + 0.000839 * t + 0.0002261 * t2 - 0.00000845 * t3 - 0.000000081 * t * t3;
        } else {
            deltat = -0.000278 + 0.000265 * t + 0.000262 * t2;
        }
        return jd1 + c1 - deltat;
    }

    /** Local day number of the k-th new moon in the calendar of {@code utcOffset}. */
    static int newMoonDay(int k, int utcOffset) {
        return (int) Math.floor(newMoon(k) + 0.5 + utcOffset / 24.0);
    }

    /** Apparent longitude of the Sun (radians, 0..2π) at Julian day {@code jdn} (UT). */
    static double sunLongitude(double jdn) {
        double t = (jdn - 2451545.0) / 36525;
        double t2 = t * t;
        double dr = Math.PI / 180;
        double m = 357.52910 + 35999.05030 * t - 0.0001559 * t2 - 0.00000048 * t * t2;
        double l0 = 280.46645 + 36000.76983 * t + 0.0003032 * t2;
        double dl = (1.914600 - 0.004817 * t - 0.000014 * t2) * Math.sin(dr * m);
        dl += (0.019993 - 0.000101 * t) * Math.sin(dr * 2 * m) + 0.000290 * Math.sin(dr * 3 * m);
        double l = (l0 + dl) * dr;
        return l - Math.PI * 2 * Math.floor(l / (Math.PI * 2));
    }

    /** Solar-term sector (0..11, 30° each) of the Sun at the start of local day {@code dayNumber}. */
    static int sunSector(int dayNumber, int utcOffset) {
        return (int) Math.floor(sunLongitude(dayNumber - 0.5 - utcOffset / 24.0) / Math.PI * 6);
    }

    /** Day number of the start of lunar month 11 (the month holding the winter solstice) of Gregorian year yy. */
    static int lunarMonth11(int yy, int utcOffset) {
        int off = julianDay(LocalDate.of(yy, 12, 31)) - 2415021;
        int k = (int) Math.floor(off / 29.530588853);
        int nm = newMoonDay(k, utcOffset);
        if (sunSector(nm, utcOffset) >= 9) {
            nm = newMoonDay(k - 1, utcOffset);
        }
        return nm;
    }

    /** Offset (in months after month 11 starting at {@code a11}) of the leap month: the first without a major term. */
    static int leapMonthOffset(int a11, int utcOffset) {
        int k = (int) Math.floor((a11 - 2415021.076998695) / 29.530588853 + 0.5);
        int last;
        int i = 1;
        int arc = sunSector(newMoonDay(k + i, utcOffset), utcOffset);
        do {
            last = arc;
            i++;
            arc = sunSector(newMoonDay(k + i, utcOffset), utcOffset);
        } while (arc != last && i < 14);
        return i - 1;
    }
}
