package vn.yourhrm.attendance;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.time.LocalTime;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.Converted;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.Layout;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.RowError;
import vn.yourhrm.attendance.internal.domain.punch.PunchLayouts.StandardRow;

/** P2C Dev3 (US-ATT-017): tenant-defined punch file layouts, pure validation and conversion. */
class PunchLayoutsTest {

    static Layout combined() {
        return new Layout("SOFT1", 3, Map.of("enrol_id", "Mã CC", "date_time", "Thời gian", "direction", "Loại",
                "verify_method", "Kiểu xác thực"), null, null, "dd/MM/yyyy HH:mm", List.of("V"), List.of("R"), "T-1");
    }

    @Test
    void aFileWithTitleRowsAndItsOwnValuesIsConvertedToTheStandardTemplate() {
        Converted c = PunchLayouts.convert(combined(), List.of(
                List.of("Báo cáo chấm công tháng"),
                List.of(""),
                List.of("STT", "MÃ CC", "Họ tên", "thoi gian", "Loại", "Kiểu xác thực"),
                List.of("1", "101", "Nguyễn A", "05/01/2027 07:58", "V", "Vân tay"),
                List.of("2", "101", "Nguyễn A", "05/01/2027 17:30", "R", "Khuôn mặt"),
                List.of("", "", "", "", "", ""),
                List.of("3", "102", "Trần B", "31/02/2027 08:00", "V", ""),
                List.of("4", "102", "Trần B", "05/01/2027 08:00", "Z", "")));
        assertThat(c.rows()).containsExactly(
                new StandardRow(4, "T-1", "101", null, LocalDate.of(2027, 1, 5), LocalTime.of(7, 58), "IN",
                        "FINGERPRINT"),
                new StandardRow(5, "T-1", "101", null, LocalDate.of(2027, 1, 5), LocalTime.of(17, 30), "OUT",
                        "FACE"));
        assertThat(c.errors()).containsExactly(new RowError(7, "date_time", "invalid-time"),
                new RowError(8, "direction", "invalid-direction"));
        assertThat(c.unmappedHeaders()).containsExactly("STT", "Họ tên");
    }

    @Test
    void separateDateAndTimeColumnsAndExcelIsoValuesAreRead() {
        Layout l = new Layout("SPLIT", 1, Map.of("employee_no", "Mã NV", "punch_date", "Ngày", "punch_time", "Giờ",
                "terminal", "Máy"), null, null, null, List.of(), List.of(), null);
        Converted c = PunchLayouts.convert(l, List.of(List.of("Mã NV", "Ngày", "Giờ", "Máy"),
                List.of("NV001", "2027-01-05", "07:59:30", ""), List.of("NV001", "2027-01-05T00:00:00", "17:01",
                        "T-9")));
        assertThat(c.errors()).isEmpty();
        assertThat(c.rows()).extracting(StandardRow::employeeNo, StandardRow::terminal, StandardRow::time,
                StandardRow::direction).containsExactly(
                org.assertj.core.groups.Tuple.tuple("NV001", null, LocalTime.of(7, 59, 30), "UNKNOWN"),
                org.assertj.core.groups.Tuple.tuple("NV001", "T-9", LocalTime.of(17, 1), "UNKNOWN"));
    }

    @Test
    void aMissingHeaderStopsTheConversion() {
        Converted c = PunchLayouts.convert(combined(), List.of(List.of("t"), List.of(), List.of("Mã CC", "Loại")));
        assertThat(c.rows()).isEmpty();
        assertThat(c.errors()).extracting(RowError::code).containsOnly("header-not-found");
    }

    @Test
    void invalidLayoutsAreRefused() {
        assertThat(PunchLayouts.validate(combined())).isEmpty();
        assertThat(PunchLayouts.validate(new Layout("X", 0, Map.of("date_time", "T", "punch_date", "D",
                "photo", "Ảnh"), null, null, "nonsense{", List.of("1"), List.of("1"), null)))
                .contains("header-row-out-of-range", "unknown-field:photo", "invalid-pattern:date_time_pattern",
                        "direction-value-both-in-and-out")
                .anyMatch(p -> p.startsWith("date-time-columns")).anyMatch(p -> p.startsWith("person-column"));
        assertThat(PunchLayouts.validate(new Layout("X", 1, Map.of("enrol_id", "ID", "date_time", "T",
                "verify_method", "Picture"), null, null, null, List.of(), List.of(), null)))
                .containsExactly("biometric-column-refused:verify_method");
    }
}
