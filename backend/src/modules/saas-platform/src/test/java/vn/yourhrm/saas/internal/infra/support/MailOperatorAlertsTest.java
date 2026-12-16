package vn.yourhrm.saas.internal.infra.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.mock.env.MockEnvironment;
import vn.yourhrm.saas.internal.application.mail.MailTransport.OutgoingMail;
import vn.yourhrm.saas.internal.application.support.OperatorAlerts.Alert;
import vn.yourhrm.saas.internal.application.support.OperatorAlerts.Type;

/** D-dev3-12: one e-mail per configured recipient, ids and deadline only, and a relay failure never propagates. */
class MailOperatorAlertsTest {

    private final UUID request = UUID.randomUUID();
    private final UUID tenant = UUID.randomUUID();
    private final Alert alert = new Alert(Type.BREAK_GLASS_REVIEW_OVERDUE, request, "INC-7", List.of(tenant),
            Instant.parse("2026-12-16T03:00:00Z"), "/platform/support/break-glass/requests");

    @Test
    void mailsEachRecipientWithoutPersonalData() {
        List<OutgoingMail> sent = new CopyOnWriteArrayList<>();
        MailOperatorAlerts alerts = new MailOperatorAlerts(m -> {
            sent.add(m);
            return "id";
        }, " sec@vendor.vn, oncall@vendor.vn ", "https://ops.yourhrm.vn/", new MockEnvironment());
        alerts.raise(alert);
        assertThat(sent).extracting(OutgoingMail::to).containsExactly("sec@vendor.vn", "oncall@vendor.vn");
        OutgoingMail m = sent.getFirst();
        assertThat(m.subject()).contains("BREAK_GLASS_REVIEW_OVERDUE").contains(request.toString());
        assertThat(m.body()).contains(tenant.toString()).contains("2026-12-16T03:00:00Z")
                .contains("https://ops.yourhrm.vn/platform/support/break-glass/requests");
        assertThat(m.html()).isFalse();
        assertThat(m.attachment()).isNull();
        assertThat(alerts.recent()).containsExactly(alert);
    }

    @Test
    void withoutRecipientsOrWithAFailingRelayOnlyTheLogRemains() {
        MailOperatorAlerts none = new MailOperatorAlerts(m -> {
            throw new AssertionError("no recipient configured");
        }, "", "", new MockEnvironment());
        none.raise(alert);
        assertThat(none.recent()).hasSize(1);
        MailOperatorAlerts failing = new MailOperatorAlerts(m -> {
            throw new IllegalStateException("relay down");
        }, "sec@vendor.vn", "", new MockEnvironment().withProperty("spring.profiles.active", "prod"));
        failing.raise(alert);
        failing.warnWhenUnconfigured();
        assertThat(failing.recent()).hasSize(1);
    }
}
