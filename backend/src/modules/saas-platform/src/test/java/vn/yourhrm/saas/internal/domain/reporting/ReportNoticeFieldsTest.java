package vn.yourhrm.saas.internal.domain.reporting;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class ReportNoticeFieldsTest {

    static final LocalDate RUN = LocalDate.of(2026, 12, 16);

    @Test
    void theDataPeriodComesFromTheParametersElseTheRunDate() {
        assertThat(ReportNoticeFields.period(Map.of("period", "2026-11"), RUN)).isEqualTo("2026-11");
        assertThat(ReportNoticeFields.period(Map.of("year", 2026, "month", 3), RUN)).isEqualTo("2026-03");
        assertThat(ReportNoticeFields.period(Map.of("fromDate", "2026-01-01", "toDate", "2026-06-30"), RUN))
                .isEqualTo("2026-01-01 – 2026-06-30");
        assertThat(ReportNoticeFields.period(Map.of("year", 2025), RUN)).isEqualTo("2025");
        assertThat(ReportNoticeFields.period(Map.of("asOf", "2026-12-01"), RUN)).isEqualTo("2026-12-01");
        assertThat(ReportNoticeFields.period(Map.of(), RUN)).isEqualTo("2026-12-16");
        assertThat(ReportNoticeFields.period(null, RUN)).isEqualTo("2026-12-16");
    }

    @Test
    void nothingButAShortPlainValueIsShown() {
        assertThat(ReportNoticeFields.period(Map.of("period", List.of("Nguyễn Thị Ánh")), RUN)).isEqualTo("2026-12-16");
        assertThat(ReportNoticeFields.period(Map.of("period", "x".repeat(31)), RUN)).isEqualTo("2026-12-16");
    }
}
