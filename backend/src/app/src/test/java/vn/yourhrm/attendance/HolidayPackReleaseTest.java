package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.nio.file.Paths;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneOffset;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.params.ParameterizedTest;
import org.junit.jupiter.params.provider.CsvSource;
import vn.yourhrm.attendance.internal.application.holiday.HolidayPackRelease;
import vn.yourhrm.attendance.internal.domain.holiday.LunarCalendar;
import vn.yourhrm.attendance.internal.domain.holiday.VnHolidayPack;
import vn.yourhrm.attendance.internal.domain.holiday.VnHolidayPack.Line;
import vn.yourhrm.shared.common.masterdata.ReleaseCsv;

/**
 * The DRAFT VN public-holiday pack 2026–2030 (ATT-002, review 2026-12-07 §3.3 / X5 / Q7) in
 * {@code database/postgresql/release-data/att/}: lunar dates against an independent reference table, the committed
 * file equals the generator's output, and a draft can never be released.
 *
 * <p>Regenerate the file after a deliberate generator change:
 * {@code ./gradlew :app:test --tests vn.yourhrm.attendance.HolidayPackReleaseTest -Dyhrm.release-data.regenerate=true}
 */
class HolidayPackReleaseTest {

    static final int FROM = 2026;
    static final int TO = 2030;
    static final int TET_DAYS_BEFORE = 1;
    static final String FILE = "att/vn-public-holidays-2026-2030.DRAFT.csv";

    static Path releaseData() {
        return Paths.get(System.getProperty("yhrm.release-data.dir", "../../../database/postgresql/release-data"));
    }

    /**
     * Reference table, independent of the algorithm. Source: NASA GSFC "Six Millennium Catalog of Phases of the Moon"
     * (Espenak &amp; Meeus, https://eclipse.gsfc.nasa.gov/phase/phases2001.html), new moons in UT; a lunar month of the
     * Vietnamese calendar starts on the VN civil date (UT+7) of its new moon. No leap month falls before month 3 in
     * these years (2025 had leap month 6, 2028 has leap month 5). Columns: year, new moon of tháng Giêng (UT), Tết in
     * Vietnam, new moon of tháng Ba (UT), Giỗ Tổ (= month-3 start + 9 days). Cross-checks: Tết 2026–2029 as in the BRD
     * review §3.3; Giỗ Tổ 2026 = 26/4 and 2027 = 16/4 as published by VN calendars (thuvienphapluat, baolamdong).
     */
    @ParameterizedTest
    @CsvSource({
            "2026, 2026-02-17T12:01, 2026-02-17, 2026-04-17T11:52, 2026-04-26",
            "2027, 2027-02-06T15:56, 2027-02-06, 2027-04-06T23:51, 2027-04-16",
            "2028, 2028-01-26T15:12, 2028-01-26, 2028-03-26T04:31, 2028-04-04",
            "2029, 2029-02-13T10:31, 2029-02-13, 2029-04-13T21:40, 2029-04-23",
            "2030, 2030-02-02T16:07, 2030-02-02, 2030-04-02T22:02, 2030-04-12"})
    void lunarDatesMatchTheReferenceTable(int year, LocalDateTime tetNewMoonUt, LocalDate tet,
            LocalDateTime month3NewMoonUt, LocalDate hungKings) {
        // the reference table is self-consistent: VN date of the new moon (UT+7)
        assertThat(vnDate(tetNewMoonUt)).isEqualTo(tet);
        assertThat(vnDate(month3NewMoonUt).plusDays(9)).isEqualTo(hungKings);
        // and the converter agrees with it
        assertThat(LunarCalendar.tet(year)).isEqualTo(tet);
        assertThat(LunarCalendar.toSolar(10, 3, year, false)).isEqualTo(hungKings);
        List<Line> pack = VnHolidayPack.generate(year, TET_DAYS_BEFORE);
        assertThat(pack).filteredOn(l -> "TET_AL".equals(l.holidayCode())).extracting(Line::holidayDate)
                .containsExactly(tet.minusDays(1), tet, tet.plusDays(1), tet.plusDays(2), tet.plusDays(3));
        assertThat(pack).filteredOn(l -> "HUNG_KINGS".equals(l.holidayCode())).extracting(Line::holidayDate)
                .containsExactly(hungKings);
    }

    /** The review's warning: Tết 2030 is 2 February in Vietnam (3 February is the UTC+8 date). */
    @Test
    void tet2030IsTheVietnameseDate() {
        assertThat(VnHolidayPack.generate(2030, 1)).filteredOn(l -> "TET_AL".equals(l.holidayCode()))
                .extracting(Line::holidayDate).contains(LocalDate.of(2030, 2, 2))
                .noneMatch(d -> d.equals(LocalDate.of(2030, 2, 6)));
    }

    /** The 2/9 adjacent-day default reproduces the notices of 2022–2025. */
    @ParameterizedTest
    @CsvSource({"2022, 2022-09-01", "2023, 2023-09-01", "2024, 2024-09-03", "2025, 2025-09-01"})
    void nationalDayAdjacentDefault(int year, LocalDate expected) {
        assertThat(VnHolidayPack.nationalDayAdjacent(year)).isEqualTo(expected);
    }

    @Test
    void eachYearHasElevenStatutoryDaysAndNoInventedSubstitutes() {
        for (int y = FROM; y <= TO; y++) {
            List<Line> pack = VnHolidayPack.generate(y, TET_DAYS_BEFORE);
            assertThat(pack).as("%d", y).hasSize(11);
            Map<String, Long> perCode = pack.stream()
                    .collect(Collectors.groupingBy(Line::holidayCode, Collectors.counting()));
            assertThat(perCode).as("%d", y).containsExactlyInAnyOrderEntriesOf(Map.of("NEW_YEAR", 1L, "TET_AL", 5L,
                    "HUNG_KINGS", 1L, "REUNIFICATION", 1L, "LABOUR", 1L, "NATIONAL_DAY", 2L));
            assertThat(pack).allMatch(l -> "PUBLIC".equals(l.dayType()) && l.substituteForDate() == null);
            assertThat(pack).allMatch(l -> VnHolidayPack.STATUS_DRAFT.equals(l.status()));
            assertThat(pack).allMatch(l -> l.legalRef().contains("[verify-legal]"));
            assertThat(VnHolidayPack.validate(pack)).isEmpty();
        }
    }

    /** The committed release file is exactly the generator's output (regenerate with the system property). */
    @Test
    void committedFileMatchesTheGenerator() throws IOException {
        String expected = HolidayPackRelease.toCsv(HolidayPackRelease.draftMetadata(FROM, TO, TET_DAYS_BEFORE),
                VnHolidayPack.generate(FROM, TO, TET_DAYS_BEFORE));
        Path file = releaseData().resolve(FILE);
        if (Boolean.getBoolean("yhrm.release-data.regenerate")) {
            Files.createDirectories(file.getParent());
            Files.writeString(file, expected, StandardCharsets.UTF_8);
        }
        assertThat(Files.readString(file, StandardCharsets.UTF_8)).isEqualTo(expected);

        ReleaseCsv csv = ReleaseCsv.read(file);
        assertThat(csv.metadata().get("status")).startsWith("DRAFT");
        List<Line> lines = HolidayPackRelease.parse(csv);
        assertThat(lines).hasSize(55).isEqualTo(VnHolidayPack.generate(FROM, TO, TET_DAYS_BEFORE));
    }

    /** X5 / Q7: a pack with DRAFT rows is refused by the release SQL unless explicitly allowed (dev / test). */
    @Test
    void draftIsNeverReleased() {
        List<Line> lines = HolidayPackRelease.parse(ReleaseCsv.read(releaseData().resolve(FILE)));
        assertThatThrownBy(() -> HolidayPackRelease.upsertSql(HolidayPackRelease.VN_TEMPLATE_CODE, "Lịch lễ VN",
                "VN holidays", lines, false)).isInstanceOf(IllegalStateException.class)
                .hasMessageContaining("not APPROVED");
        String sql = HolidayPackRelease.upsertSql(HolidayPackRelease.VN_TEMPLATE_CODE, "Lịch lễ VN", "VN holidays",
                lines, true);
        assertThat(sql).contains("PLATFORM_TEMPLATE", "date '2030-02-02'", "holiday_date_uq");
    }

    private static LocalDate vnDate(LocalDateTime ut) {
        return ut.atOffset(ZoneOffset.UTC).withOffsetSameInstant(ZoneOffset.ofHours(7)).toLocalDate();
    }
}
