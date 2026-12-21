package vn.yourhrm.saas.internal.domain.messaging;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import org.junit.jupiter.api.Test;

/** BR-SAAS-066 sending rules (D-dev4-09/10). */
class MessagePolicyTest {

    static Instant vn(String localDateTime) {
        return ZonedDateTime.of(java.time.LocalDateTime.parse(localDateTime), MessagePolicy.VIETNAM).toInstant();
    }

    @Test
    void theSendingWindowIsInVietnamTimeAndTheMessageWaitsForTheNextOpening() {
        LocalTime start = LocalTime.of(7, 0);
        LocalTime end = LocalTime.of(21, 0);
        assertThat(MessagePolicy.nextOpening(vn("2027-01-04T07:00:00"), start, end)).isEmpty();
        assertThat(MessagePolicy.nextOpening(vn("2027-01-04T20:59:59"), start, end)).isEmpty();
        assertThat(MessagePolicy.nextOpening(vn("2027-01-04T06:30:00"), start, end))
                .contains(vn("2027-01-04T07:00:00"));
        assertThat(MessagePolicy.nextOpening(vn("2027-01-04T21:00:00"), start, end))
                .contains(vn("2027-01-05T07:00:00"));
        // 23:30 VN is 16:30 UTC of the same day: the next opening is the next VN morning
        assertThat(MessagePolicy.nextOpening(vn("2027-01-04T23:30:00"), start, end))
                .contains(vn("2027-01-05T07:00:00"));
        // the window is the tenant's, not hard-coded
        assertThat(MessagePolicy.nextOpening(vn("2027-01-04T07:30:00"), LocalTime.of(8, 0), LocalTime.of(17, 30)))
                .contains(vn("2027-01-04T08:00:00"));
    }

    @Test
    void transactionalOnlyAndNoPromotionalWording() {
        assertThat(MessagePolicy.transactional("WORKFLOW")).isTrue();
        assertThat(MessagePolicy.transactional("REMINDER")).isTrue();
        assertThat(MessagePolicy.transactional("ANNOUNCEMENT")).isFalse();
        assertThat(MessagePolicy.promotional("Mã OTP của bạn là 123456")).isFalse();
        assertThat(MessagePolicy.promotional("Phiếu lương tháng 11 đã sẵn sàng")).isFalse();
        assertThat(MessagePolicy.promotional("KHUYẾN MÃI lớn cuối năm")).isTrue();
        assertThat(MessagePolicy.promotional("Ưu  đãi dành cho bạn")).isTrue();
        assertThat(MessagePolicy.promotional("Get a voucher now")).isTrue();
    }

    @Test
    void pushIsGenericAndNumbersAreMasked() {
        assertThat(MessagePolicy.genericPushText("vi-VN")).isEqualTo("Bạn có thông báo mới trên YourHRM");
        assertThat(MessagePolicy.genericPushText("en-US")).isEqualTo("You have a new notification in YourHRM");
        assertThat(MessagePolicy.maskNumber("0912345678")).isEqualTo("******5678");
        assertThat(MessagePolicy.normalisePhone("091 234-5678")).contains("0912345678");
        assertThat(MessagePolicy.normalisePhone("+84 912 345 678")).contains("+84912345678");
        assertThat(MessagePolicy.normalisePhone("abc")).isEmpty();
    }
}
