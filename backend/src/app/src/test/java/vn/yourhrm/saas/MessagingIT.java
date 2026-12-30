package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalTime;
import java.time.ZonedDateTime;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.api.SmsSender;
import vn.yourhrm.saas.internal.application.messaging.MessagingWorker;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestNotificationTemplates;

/**
 * Messaging channels SMS brandname, Zalo ZNS and push (BR-SAAS-066; D-dev4-09/10/11): channel settings, Core's
 * notifications fanned out to the switched-on channels, suppression with the reason (no number, opt-out,
 * promotional text), the sending window (OTP exempt), push to registered devices, content erased when final, tenant
 * isolation.
 */
class MessagingIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    @Autowired
    Notifications notifications;

    @Autowired
    SmsSender sms;

    @Autowired
    MessagingWorker worker;

    record World(UUID tenant, TestUser admin, TestUser employee) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        TestUser admin = PPL.userWith(tenant, "TENANT", List.of(), SaasPermissions.MESSAGING_CHANNEL_VIEW,
                SaasPermissions.MESSAGING_CHANNEL_UPDATE);
        TestUser employee = FIX.user(tenant, slug + "-emp@test.local");
        return new World(tenant, admin, employee);
    }

    ResultActions json(TestUser user, MockHttpServletRequestBuilder b, String body) throws Exception {
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static <T> T in(TestUser user, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "t", "vi-VN"), call);
    }

    /** A window of the current day that does not contain now (Vietnam time). */
    static String[] closedWindow() {
        int h = ZonedDateTime.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh")).getHour();
        return h < 12 ? new String[] {"13:00", "14:00"} : new String[] {"01:00", "02:00"};
    }

    void enable(World w, String channel, String credentials, String settings) throws Exception {
        json(w.admin(), put("/api/v1/saas/messaging/channels/" + channel + "/credentials"), credentials)
                .andExpect(status().isOk());
        json(w.admin(), put("/api/v1/saas/messaging/channels/" + channel), settings).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(true));
    }

    UUID notify(World w, String event) throws Exception {
        return in(w.admin(), () -> notifications.send(new SendRequest(event, "pay", Recipients.users(
                w.employee().userId()), Map.of("period", "11/2026"), "pay.run", UUID.randomUUID(), "/payroll/runs/1",
                null, null))).notificationIds().get(0);
    }

    static Map<String, Object> delivery(UUID notificationId, String channel) {
        return ADMIN.queryForMap("select status, last_error from core.notification_delivery where notification_id = ?"
                + " and channel = ?", notificationId, channel);
    }

    @Test
    void channelsAreConfiguredWithRegisteredBrandnameAndCredentialsNeverReturned() throws Exception {
        World a = world("msg-cfg-a");
        World b = world("msg-cfg-b");
        mvc.perform(get("/api/v1/saas/messaging/channels").with(as(a.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3))
                .andExpect(jsonPath("$[?(@.channel == 'SMS')].enabled").value(false))
                .andExpect(jsonPath("$[?(@.channel == 'SMS')].windowStart").value("07:00"))
                .andExpect(jsonPath("$[?(@.channel == 'SMS')].windowEnd").value("21:00"));
        mvc.perform(get("/api/v1/saas/messaging/providers").with(as(a.admin())))
                .andExpect(jsonPath("$[?(@.code == 'sim-sms')].dataResidency").value("VN"));
        // without credentials, or without a registered brandname, SMS stays off
        json(a.admin(), put("/api/v1/saas/messaging/channels/SMS"), "{\"enabled\":true,\"senderName\":\"ACME\","
                + "\"senderRegistered\":true}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("credentials-incomplete"));
        json(a.admin(), put("/api/v1/saas/messaging/channels/SMS/credentials"),
                "{\"apiKey\":\"k-1\",\"secretKey\":\"TOP-SECRET-SMS\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.credentialsComplete").value(true));
        json(a.admin(), put("/api/v1/saas/messaging/channels/SMS"), "{\"enabled\":true,\"senderName\":\"ACME\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("sender-not-registered"));
        json(a.admin(), put("/api/v1/saas/messaging/channels/SMS"), "{\"enabled\":false,\"windowStart\":\"22:00\","
                + "\"windowEnd\":\"06:00\"}").andExpect(status().isUnprocessableContent());
        String view = json(a.admin(), put("/api/v1/saas/messaging/channels/SMS"), "{\"enabled\":true,"
                + "\"senderName\":\"ACME\",\"senderRegistered\":true,\"eventCodes\":[\"pay.TEST_REMINDER\"],"
                + "\"windowStart\":\"06:30\",\"windowEnd\":\"22:00\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.windowStart").value("06:30"))
                .andReturn().getResponse().getContentAsString();
        assertThat(view).doesNotContain("TOP-SECRET-SMS").doesNotContain("k-1");
        assertThat(ADMIN.queryForObject("select encode(credentials_enc, 'escape') from saas.messaging_channel"
                + " where tenant_id = ? and channel = 'SMS'", String.class, a.tenant())).doesNotContain("TOP-SECRET-SMS");
        String audit = ADMIN.queryForObject("""
                select string_agg(change::text, ' ') from audit.audit_event where tenant_id = ?
                   and object_type = 'messaging_channel'""", String.class, a.tenant());
        assertThat(audit).contains("<encrypted:changed>").doesNotContain("TOP-SECRET-SMS");

        // isolation and permission
        mvc.perform(get("/api/v1/saas/messaging/channels").with(as(b.admin())))
                .andExpect(jsonPath("$[?(@.channel == 'SMS')].enabled").value(false));
        json(a.employee(), put("/api/v1/saas/messaging/channels/PUSH"), "{\"enabled\":false}")
                .andExpect(status().isForbidden());
    }

    @Test
    void notificationsFanOutToTheChannelsAndAreSuppressedWithTheReason() throws Exception {
        World w = world("msg-fan");
        enable(w, "SMS", "{\"apiKey\":\"k\",\"secretKey\":\"s\"}", "{\"enabled\":true,\"senderName\":\"ACME\","
                + "\"senderRegistered\":true,\"eventCodes\":[\"pay.TEST_REMINDER\",\"pay.TEST_PAYSLIP\"],"
                + "\"windowStart\":\"00:00\",\"windowEnd\":\"23:59\"}");
        enable(w, "PUSH", "{\"serverKey\":\"push-key\"}", "{\"enabled\":true,\"eventCodes\":[\"pay.TEST_REMINDER\","
                + "\"pay.TEST_PAYSLIP\"]}");

        // no number known (People does not implement ContactPhones yet): SMS SUPPRESSED; no device: push SUPPRESSED
        UUID first = notify(w, TestNotificationTemplates.REMINDER);
        assertThat(delivery(first, "SMS").get("status")).isEqualTo("QUEUED");
        worker.drain(20);
        assertThat(delivery(first, "SMS")).containsEntry("status", "SUPPRESSED").containsEntry("last_error",
                "no-mobile-number");
        assertThat(delivery(first, "PUSH")).containsEntry("status", "SUPPRESSED").containsEntry("last_error",
                "no-push-device");

        // the employee registers a device: push is SENT with a generic text; the token is stored encrypted
        String device = json(w.employee(), post("/api/v1/saas/messaging/me/push-devices"),
                "{\"platform\":\"ANDROID\",\"token\":\"fcm-token-ABCDEF-123456\"}").andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        assertThat(device).doesNotContain("fcm-token");
        assertThat(ADMIN.queryForObject("select encode(token_enc, 'escape') from saas.push_device where tenant_id = ?",
                String.class, w.tenant())).doesNotContain("fcm-token-ABCDEF-123456");
        UUID second = notify(w, TestNotificationTemplates.REMINDER);
        worker.drain(20);
        assertThat(delivery(second, "PUSH").get("status")).isEqualTo("SENT");
        assertThat(ADMIN.queryForObject("select count(*) from saas.message where tenant_id = ? and status <> 'QUEUED'"
                + " and content_enc is not null", Integer.class, w.tenant())).as("content erased when final").isZero();

        // opt-out of a non-mandatory category; a mandatory one still goes
        json(w.employee(), put("/api/v1/saas/messaging/me/opt-outs"), "[{\"channel\":\"PUSH\",\"category\":\"REMINDER\"},"
                + "{\"channel\":\"PUSH\",\"category\":\"PAYSLIP\"}]").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        UUID optedOut = notify(w, TestNotificationTemplates.REMINDER);
        assertThat(delivery(optedOut, "PUSH")).containsEntry("status", "SUPPRESSED").containsEntry("last_error",
                "opted-out");
        UUID mandatory = in(w.admin(), () -> notifications.send(new SendRequest(TestNotificationTemplates.PAYSLIP,
                "pay", Recipients.users(w.employee().userId()), Map.of("period", "11/2026"), "pay.payslip",
                UUID.randomUUID(), "/ess/payslips/2026-11", null, null))).notificationIds().get(0);
        worker.drain(20);
        assertThat(delivery(mandatory, "PUSH").get("status")).isEqualTo("SENT");

        // the delivery log is masked and per tenant
        mvc.perform(get("/api/v1/saas/messaging/messages?channel=PUSH").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].recipientMasked").value("1 device(s)"));
        World other = world("msg-fan-other");
        mvc.perform(get("/api/v1/saas/messaging/messages").with(as(other.admin())))
                .andExpect(jsonPath("$.length()").value(0));
        // removing the device
        mvc.perform(delete("/api/v1/saas/messaging/me/push-devices/" + JsonPath.read(device, "$.id"))
                .with(as(w.employee()))).andExpect(status().isNoContent());
        mvc.perform(get("/api/v1/saas/messaging/me/push-devices").with(as(w.employee())))
                .andExpect(jsonPath("$.length()").value(0));
        // a channel not switched on for the event gets no delivery at all
        json(w.admin(), put("/api/v1/saas/messaging/channels/SMS"), "{\"eventCodes\":[]}").andExpect(status().isOk());
        UUID none = notify(w, TestNotificationTemplates.REMINDER);
        assertThat(ADMIN.queryForObject("select count(*) from core.notification_delivery where notification_id = ?"
                + " and channel = 'SMS'", Integer.class, none)).isZero();
    }

    /**
     * SAAS-P2C-12: the PWA reads the Web Push configuration (off without a VAPID key, as in tests; the tenant's PUSH
     * switch) and registers the browser's subscription as a WEB device; push then reaches it with the generic text.
     */
    @Test
    void aBrowserSubscriptionIsAWebPushDevice() throws Exception {
        World w = world("msg-webpush");
        mvc.perform(get("/api/v1/saas/messaging/me/web-push").with(as(w.employee()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.enabled").value(false)).andExpect(jsonPath("$.channelEnabled").value(false));
        enable(w, "PUSH", "{\"serverKey\":\"push-key\"}", "{\"enabled\":true,\"eventCodes\":[\"pay.TEST_REMINDER\"]}");
        mvc.perform(get("/api/v1/saas/messaging/me/web-push").with(as(w.employee())))
                .andExpect(jsonPath("$.channelEnabled").value(true));
        String subscription = "{\"endpoint\":\"https://push.example.invalid/send/abc123\",\"expirationTime\":null,"
                + "\"keys\":{\"p256dh\":\"BKey\",\"auth\":\"authSecret\"}}";
        String body = "{\"platform\":\"WEB\",\"token\":\"" + subscription.replace("\"", "\\\"") + "\"}";
        String device = json(w.employee(), post("/api/v1/saas/messaging/me/push-devices"), body)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.platform").value("WEB")).andReturn()
                .getResponse().getContentAsString();
        assertThat(device).doesNotContain("push.example.invalid").doesNotContain("authSecret");
        UUID sent = notify(w, TestNotificationTemplates.REMINDER);
        worker.drain(20);
        assertThat(delivery(sent, "PUSH").get("status")).isEqualTo("SENT");
    }

    @Test
    void transactionalSmsWaitsForTheWindowButOtpGoesAtOnce() throws Exception {
        World w = world("msg-sms");
        String[] closed = closedWindow();
        enable(w, "SMS", "{\"apiKey\":\"k\",\"secretKey\":\"s\"}", "{\"enabled\":true,\"senderName\":\"ACME\","
                + "\"senderRegistered\":true,\"windowStart\":\"" + closed[0] + "\",\"windowEnd\":\"" + closed[1] + "\"}");

        SmsSender.Result otp = sms.send(new SmsSender.Sms(w.tenant(), "0912 345 678", SmsSender.OTP,
                "Ma OTP YourHRM: 482913"));
        SmsSender.Result later = sms.send(new SmsSender.Sms(w.tenant(), "0912345679", SmsSender.TRANSACTIONAL,
                "Hop dong cua ban da duoc ky."));
        SmsSender.Result promo = sms.send(new SmsSender.Sms(w.tenant(), "0912345670", SmsSender.TRANSACTIONAL,
                "Khuyến mãi lớn cuối năm"));
        assertThat(otp.status()).isEqualTo("QUEUED");
        assertThat(promo.status()).isEqualTo("SUPPRESSED");
        assertThat(promo.reason()).isEqualTo("promotional-content");
        worker.drain(20);
        Map<String, Object> o = ADMIN.queryForMap("select status, recipient_masked, content_enc is null as erased"
                + " from saas.message where id = ?", otp.messageId());
        assertThat(o).containsEntry("status", "SENT").containsEntry("recipient_masked", "******5678")
                .containsEntry("erased", true);
        Map<String, Object> l = ADMIN.queryForMap("select status, not_before is not null as waiting, content_enc is not"
                + " null as kept from saas.message where id = ?", later.messageId());
        assertThat(l).containsEntry("status", "QUEUED").containsEntry("waiting", true).containsEntry("kept", true);
        LocalTime opening = LocalTime.parse(closed[0]);
        assertThat(ADMIN.queryForObject("select (not_before at time zone 'Asia/Ho_Chi_Minh')::time from saas.message"
                + " where id = ?", LocalTime.class, later.messageId())).isEqualTo(opening);

        // a failing number is retried, then FAILED, content erased
        SmsSender.Result bad = sms.send(new SmsSender.Sms(w.tenant(), "0912340000", SmsSender.OTP, "Ma OTP: 1"));
        worker.drain(20);
        assertThat(ADMIN.queryForMap("select status, content_enc is null as erased from saas.message where id = ?",
                bad.messageId())).containsEntry("status", "FAILED").containsEntry("erased", true);

        // the platform sender (sign-up, no tenant yet) sends at once and keeps nothing
        SmsSender.Result signup = sms.send(new SmsSender.Sms(null, "0987654321", SmsSender.OTP, "Ma OTP: 7788"));
        assertThat(signup.status()).isEqualTo("SENT");
        assertThat(ADMIN.queryForObject("select count(*) from saas.message where id = ?", Integer.class,
                signup.messageId())).isZero();
    }
}
