package vn.yourhrm.saas.internal.application.notice;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import org.junit.jupiter.api.Test;

class LegalPackNoticeConsumerTest {

    @Test
    void classifiesTheNotice() {
        LocalDate pub = LocalDate.of(2026, 12, 16);
        assertThat(LegalPackNoticeConsumer.classify(pub, pub.plusDays(7), 7)).isEqualTo("NOTICE 7d");
        assertThat(LegalPackNoticeConsumer.classify(pub, pub.plusDays(6), 7)).isEqualTo("SHORT_NOTICE 6d");
        assertThat(LegalPackNoticeConsumer.classify(pub, pub.minusDays(15), 7)).isEqualTo("RETROACTIVE -15d");
    }
}
