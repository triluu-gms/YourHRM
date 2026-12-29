package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasItem;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.CorePermissions;
import vn.yourhrm.core.api.Notifications;
import vn.yourhrm.core.api.Notifications.Recipients;
import vn.yourhrm.core.api.Notifications.SendRequest;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.identity.IdentityEventCopyService;
import vn.yourhrm.saas.internal.application.mail.MailTransport;
import vn.yourhrm.saas.internal.application.mail.MailWorker;
import vn.yourhrm.saas.internal.application.mail.SaasMailService;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.SecurityEvent;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.identity.InMemoryIdentityProvider;
import vn.yourhrm.saas.internal.infra.mail.MailStore;
import vn.yourhrm.shared.common.delivery.EmailAttachments;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestEmailAdapter;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestNotificationTemplates;

/**
 * SaaS → Core audit and delivery wiring of BR-CORE-091 and BR-CORE-070: the identity provider's sign-in / MFA /
 * password events reach the tenant's audit store ({@code audit.audit_event}) exactly once, attributed to the tenant
 * user and found by the audit search's security filter; and a Core e-mail notification sent through the SaaS mail
 * pipeline reports its delivery status back to Core.
 */
class IdentityAuditTrailIT extends IntegrationTest {

    @Autowired
    InMemoryIdentityProvider idp;

    @Autowired
    IdentityEventCopyService copy;

    @Autowired
    Notifications notifications;

    @Autowired
    SaasMailService mail;

    @Autowired
    MailStore mailStore;

    @Autowired
    QuotaService quotas;

    @Autowired
    JsonMapper json;

    @Autowired
    @Qualifier(SaasDb.TX)
    PlatformTransactionManager saasTx;

    static String sfx() {
        return Ids.newId().toString().substring(24);
    }

    static <T> T in(UUID tenant, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "it", "it", null), op);
    }

    private static long securityRows(UUID tenant, String action) {
        return ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and object_type = 'security' and action = ?
                   and change ->> 'source' = 'IDENTITY_PROVIDER'""", Long.class, tenant, action);
    }

    @Test
    void identityEventsAreCopiedIntoTheTenantAuditOnceAndFoundAsSecurityEvents() throws Exception {
        UUID tenant = FIX.tenant("idaud-" + sfx());
        UUID other = FIX.tenant("idaud-o-" + sfx());
        TestUser owner = FIX.owner(tenant);
        UUID identity = owner.identityId();
        idp.member(tenant, identity);
        Instant now = Instant.now();
        Instant failedAt = now.minusSeconds(400);
        idp.record(tenant, new SecurityEvent(now.minusSeconds(600), "LOGIN", identity, null, "10.1.0.1"));
        idp.record(tenant, new SecurityEvent(failedAt, "LOGIN_ERROR", identity, "invalid_user_credentials",
                "10.1.0.9"));
        // two events in the same millisecond stay two events
        idp.record(tenant, new SecurityEvent(failedAt, "LOGIN_ERROR", identity, "invalid_user_credentials",
                "10.1.0.10"));
        idp.record(tenant, new SecurityEvent(now.minusSeconds(300), "LOCKOUT", identity, "user_temporarily_disabled",
                "10.1.0.9"));
        idp.record(tenant, new SecurityEvent(now.minusSeconds(200), "MFA_ENROLLED", identity, null, null));
        idp.record(tenant, new SecurityEvent(now.minusSeconds(150), "OTHER", identity, null, null));
        idp.record(other, new SecurityEvent(now.minusSeconds(100), "LOGIN", identity, null, null));

        IdentityEventCopyService.Result first = copy.copy(tenant);
        assertThat(first.error()).isNull();
        assertThat(first.copied()).isEqualTo(6); // OTHER is read but Core writes nothing for it
        assertThat(securityRows(tenant, "LOGIN_SUCCEEDED")).isEqualTo(1);
        assertThat(securityRows(tenant, "LOGIN_FAILED")).isEqualTo(3); // two errors + the lockout
        assertThat(securityRows(tenant, "MFA_ENROLLED")).isEqualTo(1);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_type = 'security'
                   and change ->> 'source' = 'IDENTITY_PROVIDER' and actor_id = ? and host(client_ip) = '10.1.0.9'""",
                Long.class, tenant, owner.userId())).isEqualTo(2L);
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and change ->> 'lockout' = 'true'""",
                Long.class, tenant)).isEqualTo(1L);
        // the other tenant's events never land here
        assertThat(ADMIN.queryForObject("select count(*) from audit.audit_event where tenant_id = ? "
                + "and change ->> 'source' = 'IDENTITY_PROVIDER'", Long.class, other)).isZero();

        // a second pass copies nothing again; a new event is copied once
        assertThat(copy.copy(tenant).copied()).isZero();
        assertThat(securityRows(tenant, "LOGIN_SUCCEEDED")).isEqualTo(1);
        idp.record(tenant, new SecurityEvent(Instant.now(), "LOGOUT", identity, null, "10.1.0.1"));
        assertThat(copy.copy(tenant).copied()).isEqualTo(1);
        assertThat(copy.copy(tenant).copied()).isZero();
        assertThat(securityRows(tenant, "LOGOUT")).isEqualTo(1);
        assertThat(ADMIN.queryForObject("select copied_total from saas.identity_event_cursor where tenant_id = ?",
                Long.class, tenant)).isEqualTo(7L);

        // the auditor finds them with the security filter of the audit search (BR-CORE-093)
        mvc.perform(get("/api/v1/core/audit/events").param("security", "true").param("userId",
                        owner.userId().toString()).with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.items[*].action", hasItem("LOGIN_SUCCEEDED")))
                .andExpect(jsonPath("$.items[*].action", hasItem("MFA_ENROLLED")))
                .andExpect(jsonPath("$.items[?(@.action == 'LOGIN_FAILED')].clientIp").value(hasItem("10.1.0.10")));

        // ... and exports the same filter (user, channel, security) through the SaaS report framework (BR-SAAS-046)
        UUID exporterRole = FIX.role(tenant, "AUDIT_EXPORT", false, CorePermissions.AUDIT_VIEW,
                SaasPermissions.REPORT_VIEW, SaasPermissions.REPORT_EXPORT);
        TestUser auditor = FIX.user(tenant, "auditor-" + sfx() + "@test.local");
        FIX.assign(auditor, exporterRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String csv = mvc.perform(post("/api/v1/saas/reports/core.audit_log/export").with(as(auditor))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"format\":\"csv\",\"parameters\":{\"security\":true,\"channel\":\"UI\",\"userId\":\""
                                + owner.userId() + "\"}}"))
                .andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).contains("LOGIN_SUCCEEDED").contains("MFA_ENROLLED").contains("10.1.0.9");
        // the export is itself audited as a personal-data export of the auditor
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and actor_id = ?
                   and action = 'PERSONAL_DATA_EXPORTED'""", Long.class, tenant, auditor.userId())).isEqualTo(1L);
    }

    @Test
    void anEmailNotificationSentThroughTheSaasMailPipelineReportsItsStatusToCore() throws Exception {
        UUID tenant = FIX.tenant("idmail-" + sfx());
        TestUser sender = FIX.owner(tenant);
        TestUser to = FIX.user(tenant, "mail-" + sfx() + "@test.local");
        String address = "an-" + sfx() + "@acme.vn";
        ADMIN.update("update core.user_account set email = ?, locale = 'vi-VN' where id = ?", address, to.userId());

        TenantContext.callWith(new TenantContext(tenant, sender.userId(), sender.identityId().toString(), "t",
                "vi-VN"), () -> notifications.send(new SendRequest(TestNotificationTemplates.REMINDER, "pay",
                Recipients.users(to.userId()), Map.of("period", "11/2026"), "pay.run", UUID.randomUUID(),
                "/payroll/runs/1", null, null)));
        TestEmailAdapter.Sent handed = TestEmailAdapter.sentTo(address).getFirst();
        String status = "select status from core.notification_delivery where id = ?";
        assertThat(ADMIN.queryForObject(status, String.class, handed.deliveryId())).isEqualTo("QUEUED");

        // what the SaaS adapter does with it: queue it in saas.mail_message, the worker sends it and reports back
        in(tenant, () -> mail.enqueue(handed.deliveryId(), handed.to(), handed.subject(), handed.body(), "HTML",
                null));
        List<MailTransport.OutgoingMail> sent = new CopyOnWriteArrayList<>();
        worker(m -> {
            sent.add(m);
            return "prov-" + handed.deliveryId();
        }).drain(20);
        assertThat(sent).anyMatch(m -> m.to().equals(address));
        assertThat(ADMIN.queryForObject(status, String.class, handed.deliveryId())).isEqualTo("SENT");
    }

    MailWorker worker(MailTransport transport) {
        ObjectProvider<MailTransport> t = new StaticListableBeanFactory(Map.of("t", transport))
                .getBeanProvider(MailTransport.class);
        ObjectProvider<EmailAttachments> none = new StaticListableBeanFactory().getBeanProvider(EmailAttachments.class);
        return new MailWorker(mailStore, mail, t, none, quotas, json, saasTx, 1, Duration.ofSeconds(1), "YourHRM",
                new StaticListableBeanFactory().getBeanProvider(
                        vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.class));
    }
}
