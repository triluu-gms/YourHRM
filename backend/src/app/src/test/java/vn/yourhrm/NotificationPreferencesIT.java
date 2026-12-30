package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.NotificationDeliveryStatus;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.core.api.Notifications.SendResult;
import vn.yourhrm.core.internal.application.NotificationService;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestEmailAdapter;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestNotificationTemplates;

/**
 * Tenant template overrides (BR-CORE-071), user preferences (BR-CORE-072), scheduling, quiet hours, digest, fallback
 * channel and delivery tracking (BR-CORE-073).
 */
class NotificationPreferencesIT extends IntegrationTest {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    @Autowired
    Notifications notifications;

    @Autowired
    NotificationDeliveryStatus deliveryStatus;

    @Autowired
    NotificationService centre;

    static UUID tenant;
    static TestUser owner;

    @BeforeAll
    static void data() {
        tenant = FIX.tenant("ntpref");
        owner = FIX.owner(tenant);
    }

    private static <T> T as(TestUser user, Callable<T> call) throws Exception {
        return TenantContext.callWith(new TenantContext(user.tenantId(), user.userId(), user.identityId().toString(),
                "t", "vi-VN"), call);
    }

    private static TestUser user(String email, String locale) {
        TestUser u = FIX.user(tenant, email.replace("@", "-") + "@test.local");
        ADMIN.update("update core.user_account set email = ?, locale = ? where id = ?", email, locale, u.userId());
        return u;
    }

    private SendResult remind(TestUser to, String period) throws Exception {
        return remind(to, period, null);
    }

    private SendResult remind(TestUser to, String period, Instant at) throws Exception {
        return as(owner, () -> notifications.send(new SendRequest(TestNotificationTemplates.REMINDER, "pay",
                Recipients.users(to.userId()), Map.of("period", period), "pay.run", UUID.randomUUID(),
                "/payroll/runs/1", null, null, at)));
    }

    private ResultActions prefs(TestUser u, String body) throws Exception {
        return mvc.perform(put("/api/v1/core/me/notification-preferences").with(as(u))
                .contentType(MediaType.APPLICATION_JSON).content(body));
    }

    private static String delivery(UUID notificationId, String channel, String column) {
        return ADMIN.queryForObject("select " + column + "::text from core.notification_delivery where notification_id = ?"
                + " and channel = ? and fallback_of_delivery_id is null", String.class, notificationId, channel);
    }

    @Test
    void tenantOverrideWinsOverTheVendorTextAndCanBeReverted() throws Exception {
        String url = "/api/v1/core/notification-template-overrides/" + TestNotificationTemplates.REMINDER + "/IN_APP/";
        mvc.perform(put(url + "vi-VN").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\":\"Nhắc\",\"body\":\"Lương {{salary}}\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-template"));
        mvc.perform(put(url + "vi-VN").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\":\"Nhắc việc (ACME)\",\"body\":\"ACME: chốt kỳ {{period}}\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.override.body").value("ACME: chốt kỳ {{period}}"))
                .andExpect(jsonPath("$.vendorBody").value("Hạn chốt {{period}}."));
        // an English override although the vendor ships Vietnamese only
        mvc.perform(put(url + "en-US").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\":\"Reminder\",\"body\":\"Close {{period}}\"}"))
                .andExpect(status().isOk());
        mvc.perform(post(url + "vi-VN/preview").with(as(owner)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"subject\":\"S\",\"body\":\"Kỳ {{period}}\",\"sample\":{\"period\":\"12/2026\"}}"))
                .andExpect(status().isOk());
        mvc.perform(get("/api/v1/core/notification-template-overrides")
                        .param("eventCode", TestNotificationTemplates.REMINDER).with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.channel == 'IN_APP' && @.locale == 'en-US')].override.body",
                        hasItem("Close {{period}}")));

        TestUser vi = user("ov-vi@acme.vn", "vi-VN");
        TestUser en = user("ov-en@acme.vn", "en-US");
        remind(vi, "11/2026");
        remind(en, "11/2026");
        assertThat(body(vi)).isEqualTo("ACME: chốt kỳ 11/2026");
        assertThat(body(en)).isEqualTo("Close 11/2026");

        mvc.perform(delete(url + "vi-VN").with(as(owner))).andExpect(status().isOk());
        mvc.perform(delete(url + "vi-VN").with(as(owner))).andExpect(status().isNotFound());
        TestUser vi2 = user("ov-vi2@acme.vn", "vi-VN");
        remind(vi2, "12/2026");
        assertThat(body(vi2)).isEqualTo("Hạn chốt 12/2026.");
        mvc.perform(delete(url + "en-US").with(as(owner))).andExpect(status().isOk());
    }

    private static String body(TestUser u) {
        return ADMIN.queryForObject("select body from core.notification where recipient_user_id = ? order by created_at desc limit 1",
                String.class, u.userId());
    }

    @Test
    void preferencesAreValidatedAndMandatoryCategoriesStayOn() throws Exception {
        TestUser u = user("pv@acme.vn", "vi-VN");
        mvc.perform(get("/api/v1/core/me/notification-preferences").with(as(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[?(@.category == 'REMINDER')].mandatory", hasItem(false)))
                .andExpect(jsonPath("$.categories[?(@.category == 'PAYSLIP')].mandatory", hasItem(true)));
        prefs(u, "{\"categories\":[{\"category\":\"PAYSLIP\",\"channels\":[]}]}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("mandatory-category"));
        prefs(u, "{\"categories\":[{\"category\":\"NOPE\",\"channels\":[\"IN_APP\"]}]}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("unknown-category"));
        prefs(u, "{\"categories\":[{\"category\":\"REMINDER\",\"channels\":[\"SMS\"]}]}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("channel-not-available"));
        prefs(u, "{\"categories\":[{\"category\":\"REMINDER\",\"channels\":[\"IN_APP\"]}]}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.categories[?(@.category == 'REMINDER')].customised", hasItem(true)));
    }

    @Test
    void optedOutUsersGetNothingAndEmailOptOutIsSuppressed() throws Exception {
        TestUser off = user("off@acme.vn", "vi-VN");
        prefs(off, "{\"categories\":[{\"category\":\"REMINDER\",\"channels\":[]}]}").andExpect(status().isOk());
        assertThat(remind(off, "11/2026").notificationIds()).isEmpty();

        TestUser inAppOnly = user("inapp@acme.vn", "vi-VN");
        prefs(inAppOnly, "{\"categories\":[{\"category\":\"REMINDER\",\"channels\":[\"IN_APP\"]}]}")
                .andExpect(status().isOk());
        UUID id = remind(inAppOnly, "11/2026").notificationIds().getFirst();
        assertThat(delivery(id, "IN_APP", "status")).isEqualTo("DELIVERED");
        assertThat(delivery(id, "EMAIL", "status")).isEqualTo("SUPPRESSED");
        assertThat(TestEmailAdapter.sentTo("inapp@acme.vn")).isEmpty();
    }

    @Test
    void scheduledSendsAreHeldUntilDue() throws Exception {
        TestUser u = user("sched@acme.vn", "vi-VN");
        UUID id = remind(u, "11/2026", Instant.now().plus(2, ChronoUnit.HOURS)).notificationIds().getFirst();
        assertThat(delivery(id, "IN_APP", "status")).isEqualTo("QUEUED");
        mvc.perform(get("/api/v1/core/notifications").with(as(u))).andExpect(jsonPath("$.unread").value(0));
        assertThat(TestEmailAdapter.sentTo("sched@acme.vn")).isEmpty();

        ADMIN.update("update core.notification set scheduled_at = now() - interval '1 minute' where id = ?", id);
        ADMIN.update("update core.notification_delivery set scheduled_for = now() - interval '1 minute' where notification_id = ?",
                id);
        as(owner, centre::dispatchDue);
        assertThat(delivery(id, "IN_APP", "status")).isEqualTo("DELIVERED");
        mvc.perform(get("/api/v1/core/notifications").with(as(u))).andExpect(jsonPath("$.unread").value(1));
        assertThat(TestEmailAdapter.sentTo("sched@acme.vn")).hasSize(1);
    }

    @Test
    void quietHoursHoldNonMandatoryEmail() throws Exception {
        TestUser u = user("quiet@acme.vn", "vi-VN");
        LocalTime now = LocalTime.now(VN).truncatedTo(ChronoUnit.MINUTES);
        prefs(u, """
                {"settings":{"quietFrom":"%s","quietTo":"%s","digestTime":"08:00"}}"""
                .formatted(now.minusHours(1), now.plusHours(2))).andExpect(status().isOk());
        UUID id = remind(u, "11/2026").notificationIds().getFirst();
        assertThat(delivery(id, "IN_APP", "status")).isEqualTo("DELIVERED"); // the inbox is never held
        assertThat(delivery(id, "EMAIL", "status")).isEqualTo("QUEUED");
        assertThat(delivery(id, "EMAIL", "scheduled_for")).isNotNull();
        assertThat(TestEmailAdapter.sentTo("quiet@acme.vn")).isEmpty();
        as(owner, centre::dispatchDue);
        assertThat(TestEmailAdapter.sentTo("quiet@acme.vn")).isEmpty(); // not due yet

        ADMIN.update("update core.notification_delivery set scheduled_for = now() - interval '1 minute' where notification_id = ?",
                id);
        as(owner, centre::dispatchDue);
        assertThat(TestEmailAdapter.sentTo("quiet@acme.vn")).hasSize(1);
    }

    @Test
    void digestCategoriesAreSentAsOneEmail() throws Exception {
        TestUser u = user("digest@acme.vn", "vi-VN");
        prefs(u, "{\"categories\":[{\"category\":\"REMINDER\",\"channels\":[\"IN_APP\",\"EMAIL\"],\"digest\":true}]}")
                .andExpect(status().isOk());
        UUID a = remind(u, "10/2026").notificationIds().getFirst();
        UUID b = remind(u, "11/2026").notificationIds().getFirst();
        assertThat(delivery(a, "EMAIL", "digest")).isEqualTo("true");
        assertThat(TestEmailAdapter.sentTo("digest@acme.vn")).isEmpty();

        ADMIN.update("""
                update core.notification_delivery set scheduled_for = now() - interval '1 minute'
                 where notification_id in (?, ?) and channel = 'EMAIL'""", a, b);
        as(owner, centre::dispatchDue);
        assertThat(TestEmailAdapter.sentTo("digest@acme.vn")).singleElement()
                .satisfies(m -> assertThat(m.body()).contains("2").contains("Nhắc việc")); // titles only, with deep links
        assertThat(delivery(a, "EMAIL", "status")).isIn("QUEUED", "SENT");
        assertThat(delivery(b, "EMAIL", "status")).isIn("QUEUED", "SENT");
        assertThat(delivery(a, "EMAIL", "dispatched_at")).isNotNull();
        assertThat(delivery(b, "EMAIL", "dispatched_at")).isNotNull();
    }

    @Test
    void bouncedEmailFallsBackToTheInboxAndIsTracked() throws Exception {
        TestUser u = user("bounce@acme.vn", "vi-VN");
        prefs(u, """
                {"categories":[{"category":"REMINDER","channels":["EMAIL"]}],
                 "settings":{"digestTime":"08:00","fallbackChannel":"IN_APP"}}""").andExpect(status().isOk());
        UUID id = remind(u, "11/2026").notificationIds().getFirst();
        assertThat(delivery(id, "IN_APP", "status")).isEqualTo("SUPPRESSED");
        mvc.perform(get("/api/v1/core/notifications").with(as(u))).andExpect(jsonPath("$.unread").value(0));

        UUID email = TestEmailAdapter.sentTo("bounce@acme.vn").getFirst().deliveryId();
        as(owner, () -> {
            deliveryStatus.report(email, "BOUNCED", null, "no such mailbox");
            return null;
        });
        mvc.perform(get("/api/v1/core/notifications").with(as(u))).andExpect(jsonPath("$.unread").value(1));
        mvc.perform(get("/api/v1/core/notification-deliveries").param("recipientUserId", u.userId().toString())
                        .with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].fallbackOfDeliveryId", hasItem(email.toString())));
    }

    // ------------------------------------------------------------------ P2C Dev1: SMS / ZNS / push (BR-CORE-073)

    private static String p2(UUID notificationId, String channel, String column) {
        return ADMIN.queryForObject("select " + column + "::text from core.notification_delivery where notification_id = ?"
                + " and channel = ?", String.class, notificationId, channel);
    }

    private void enablePush() throws Exception {
        TestUser admin = new PeopleFixtures(ADMIN, FIX).userWith(tenant, "TENANT", List.of(),
                SaasPermissions.MESSAGING_CHANNEL_VIEW, SaasPermissions.MESSAGING_CHANNEL_UPDATE);
        mvc.perform(put("/api/v1/saas/messaging/channels/PUSH/credentials").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{\"serverKey\":\"push-key\"}"))
                .andExpect(status().isOk());
        mvc.perform(put("/api/v1/saas/messaging/channels/PUSH").with(as(admin)).contentType(MediaType.APPLICATION_JSON)
                .content("{\"enabled\":true,\"eventCodes\":[\"" + TestNotificationTemplates.REMINDER + "\"]}"))
                .andExpect(status().isOk());
    }

    @Test
    void quietHoursAndScheduledSendsHoldThePushChannelUntilDue() throws Exception {
        enablePush();
        TestUser u = user("quiet-push@acme.vn", "vi-VN");
        LocalTime now = LocalTime.now(VN).truncatedTo(ChronoUnit.MINUTES);
        prefs(u, """
                {"settings":{"quietFrom":"%s","quietTo":"%s","digestTime":"08:00"}}"""
                .formatted(now.minusHours(1), now.plusHours(2))).andExpect(status().isOk());
        UUID id = remind(u, "12/2026").notificationIds().getFirst();
        assertThat(p2(id, "PUSH", "status")).isEqualTo("QUEUED");
        assertThat(p2(id, "PUSH", "scheduled_for")).isNotNull();
        assertThat(p2(id, "PUSH", "adapter_job_id")).isNull(); // not handed to SaaS during the quiet hours
        as(owner, centre::dispatchDue);
        assertThat(p2(id, "PUSH", "adapter_job_id")).isNull();

        ADMIN.update("update core.notification_delivery set scheduled_for = now() - interval '1 minute'"
                + " where notification_id = ? and channel = 'PUSH'", id);
        as(owner, centre::dispatchDue);
        assertThat(p2(id, "PUSH", "dispatched_at")).isNotNull();
        assertThat(p2(id, "PUSH", "adapter_job_id")).isNotNull(); // queued at the SaaS messaging worker

        // a scheduled send (no quiet hours) is held too, and was never handed over early
        TestUser later = user("later-push@acme.vn", "vi-VN");
        UUID scheduled = remind(later, "12/2026", Instant.now().plus(2, ChronoUnit.HOURS)).notificationIds().getFirst();
        assertThat(p2(scheduled, "PUSH", "status")).isEqualTo("QUEUED");
        assertThat(p2(scheduled, "PUSH", "scheduled_for")).isNotNull();
        assertThat(p2(scheduled, "PUSH", "adapter_job_id")).isNull();
    }

    @Test
    void aBouncedEmailFallsBackToSmsThroughTheSaasAdapter() throws Exception {
        TestUser u = user("bounce-sms@acme.vn", "vi-VN");
        prefs(u, """
                {"categories":[{"category":"REMINDER","channels":["IN_APP","EMAIL"]}],
                 "settings":{"digestTime":"08:00","fallbackChannel":"SMS"}}""").andExpect(status().isOk());
        remind(u, "12/2026");
        UUID email = TestEmailAdapter.sentTo("bounce-sms@acme.vn").getFirst().deliveryId();
        as(owner, () -> {
            deliveryStatus.report(email, "BOUNCED", null, "no such mailbox");
            return null;
        });
        // the SMS channel is not switched on for the tenant: SaaS answers channel-disabled, Core no longer records
        // "No delivery adapter"
        assertThat(ADMIN.queryForObject("""
                select status || ':' || last_error from core.notification_delivery
                 where fallback_of_delivery_id = ? and channel = 'SMS'""", String.class, email))
                .isEqualTo("SUPPRESSED:channel-disabled");
    }
}
