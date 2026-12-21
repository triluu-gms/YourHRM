package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.CopyOnWriteArrayList;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.beans.factory.support.StaticListableBeanFactory;
import org.springframework.http.MediaType;
import org.springframework.transaction.PlatformTransactionManager;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.mail.MailTransport;
import vn.yourhrm.saas.internal.application.mail.MailWorker;
import vn.yourhrm.saas.internal.application.mail.SaasMailService;
import vn.yourhrm.saas.internal.application.ops.QuotaService;
import vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService;
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.mail.MailStore;
import vn.yourhrm.saas.internal.infra.whitelabel.InMemoryDomainNetwork;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.delivery.EmailAttachments;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestEntitlements;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * White-label (BR-SAAS-029) and custom domain (BR-SAAS-030): branding with contrast and image checks, applied only
 * while the add-on is on; sender domain verified by its DNS records then used as From; custom host name verified,
 * the edge allowed to issue, certificate tracked to ACTIVE; host → tenant on the sign-in page; nightly re-check.
 */
class WhiteLabelIT extends IntegrationTest {

    private static final String BASE = "/api/v1/saas/white-label";
    private static final byte[] PNG = {(byte) 0x89, 'P', 'N', 'G', 0x0d, 0x0a, 0x1a, 0x0a, 0, 0, 0, 13, 'I', 'H'};

    @Autowired
    InMemoryDomainNetwork dns;

    @Autowired
    MailStore mailStore;

    @Autowired
    SaasMailService mail;

    @Autowired
    QuotaService quotas;

    @Autowired
    JsonMapper json;

    @Autowired
    @Qualifier(SaasDb.TX)
    PlatformTransactionManager saasTx;

    @Autowired
    ObjectProvider<WhiteLabelService> whiteLabel;

    @AfterEach
    void clearDns() {
        dns.clear();
    }

    record Admin(UUID tenant, String slug, TestUser owner, TestUser viewer) {
    }

    Admin admin(String prefix) {
        UUID tenant = FIX.tenant(prefix);
        String slug = ADMIN.queryForObject("select slug from saas.tenant where id = ?", String.class, tenant);
        TestUser owner = FIX.owner(tenant);
        UUID role = FIX.role(tenant, "R_WL", false, SaasPermissions.WHITE_LABEL_VIEW,
                SaasPermissions.WHITE_LABEL_UPDATE);
        FIX.assign(owner, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser viewer = FIX.user(tenant, "viewer@" + prefix + ".local");
        UUID viewRole = FIX.role(tenant, "R_WL_VIEW", false, SaasPermissions.WHITE_LABEL_VIEW);
        FIX.assign(viewer, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return new Admin(tenant, slug, owner, viewer);
    }

    @Test
    void brandingIsCheckedAndAppliedOnlyWhileTheAddOnIsOn() throws Exception {
        Admin a = admin("wlb");

        mvc.perform(get("/api/v1/saas/branding").with(as(a.viewer())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.productName").doesNotExist());
        mvc.perform(get(BASE).with(as(a.viewer())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.whiteLabel").value("ENABLED"))
                .andExpect(jsonPath("$.defaultHost").value(a.slug() + ".yourhrm.vn"));

        // viewers cannot change; a pale colour fails the contrast rule; a bad name is refused
        mvc.perform(put(BASE + "/branding").with(as(a.viewer())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productName\":\"Acme HR\"}"))
                .andExpect(status().isForbidden());
        mvc.perform(put(BASE + "/branding").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productName\":\"Acme HR\",\"primaryColor\":\"#FFEE88\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("brand-color-low-contrast"));
        mvc.perform(put(BASE + "/branding").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productName\":\"<b>Acme</b>\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-product-name"));
        mvc.perform(put(BASE + "/branding").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productName\":\" Acme HR \",\"primaryColor\":\"#1D4ED8\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branding.productName").value("Acme HR"))
                .andExpect(jsonPath("$.branding.primaryColor").value("#1d4ed8"))
                .andExpect(jsonPath("$.branding.version").value(1));

        // logo: recognised by its bytes (an SVG / script is refused whatever the Content-Type says)
        mvc.perform(put(BASE + "/branding/logo").with(as(a.owner())).contentType(MediaType.IMAGE_PNG)
                        .content("<svg onload=alert(1)>".getBytes()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("logo-unsupported-type"));
        mvc.perform(put(BASE + "/branding/logo").with(as(a.owner())).contentType(MediaType.IMAGE_PNG)
                        .content(new byte[WhiteLabelService.MAX_LOGO_BYTES + 1]))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("logo-too-large"));
        mvc.perform(put(BASE + "/branding/logo").with(as(a.owner())).contentType(MediaType.IMAGE_PNG).content(PNG))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.branding.hasLogo").value(true))
                .andExpect(jsonPath("$.branding.version").value(2));

        mvc.perform(get("/api/v1/saas/branding").with(as(a.viewer())))
                .andExpect(jsonPath("$.productName").value("Acme HR"))
                .andExpect(jsonPath("$.primaryColor").value("#1d4ed8"))
                .andExpect(jsonPath("$.logoVersion").isNotEmpty());
        mvc.perform(get("/api/v1/saas/branding/logo").with(as(a.viewer())))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Type", "image/png"))
                .andExpect(header().string("X-Content-Type-Options", "nosniff"))
                .andExpect(content().bytes(PNG));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'WHITE_LABEL_CHANGED'""",
                Integer.class, a.tenant())).isEqualTo(2);

        // the sign-in page of the default host shows the branding (slug only)
        mvc.perform(get("/api/v1/public/tenant-host").param("host", a.slug() + ".YourHRM.vn:443"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slug").value(a.slug()))
                .andExpect(jsonPath("$.custom").value(false))
                .andExpect(jsonPath("$.branding.productName").value("Acme HR"))
                .andExpect(jsonPath("$.tenantId").doesNotExist());
        mvc.perform(get("/api/v1/public/tenant-host/logo").param("host", a.slug() + ".yourhrm.vn"))
                .andExpect(status().isOk())
                .andExpect(content().bytes(PNG));
        mvc.perform(get("/api/v1/public/tenant-host").param("host", "nobody.yourhrm.vn"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/tenant-host").param("host", "a.b." + a.slug() + ".yourhrm.vn"))
                .andExpect(status().isNotFound());

        // add-on ended: YourHRM look again, the values are kept, changes refused, reset still allowed
        TestEntitlements.set(a.tenant(), "addon.white_label", Access.READ_ONLY);
        try {
            mvc.perform(get("/api/v1/saas/branding").with(as(a.viewer())))
                    .andExpect(jsonPath("$.productName").doesNotExist());
            mvc.perform(get("/api/v1/saas/branding/logo").with(as(a.viewer())))
                    .andExpect(status().isNotFound());
            mvc.perform(get(BASE).with(as(a.owner())))
                    .andExpect(jsonPath("$.whiteLabel").value("READ_ONLY"))
                    .andExpect(jsonPath("$.branding.productName").value("Acme HR"));
            mvc.perform(put(BASE + "/branding").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                            .content("{\"productName\":\"Other\"}"))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("feature-read-only"));
            mvc.perform(delete(BASE + "/branding").with(as(a.owner())))
                    .andExpect(status().isOk())
                    .andExpect(jsonPath("$.branding").doesNotExist());
        } finally {
            TestEntitlements.set(a.tenant(), "addon.white_label", Access.ENABLED);
        }
    }

    @Test
    void aVerifiedSenderDomainBecomesTheFromAddressAndFallsBackWhenARecordGoes() throws Exception {
        Admin a = admin("wls");
        mvc.perform(put(BASE + "/branding").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"productName\":\"Acme HR\"}"))
                .andExpect(status().isOk());

        mvc.perform(put(BASE + "/sender-domain").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"domain\":\"mail.yourhrm.vn\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("domain-of-the-platform"));
        String domain = "acme-" + a.slug() + ".vn";
        String body = mvc.perform(put(BASE + "/sender-domain").with(as(a.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"domain\":\"" + domain.toUpperCase() + "\",\"localPart\":\"HR\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.senderDomain.domain").value(domain))
                .andExpect(jsonPath("$.senderDomain.fromAddress").value("hr@" + domain))
                .andExpect(jsonPath("$.senderDomain.status").value("PENDING"))
                .andExpect(jsonPath("$.senderDomain.records.length()").value(3))
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(body).path("senderDomain").path("records").get(0).path("value").asString();

        // another tenant cannot take the same domain
        Admin other = admin("wls2");
        mvc.perform(put(BASE + "/sender-domain").with(as(other.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"domain\":\"" + domain + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("sender-domain-taken"));

        // only two of three records: still PENDING, the missing one named; mail keeps the platform From
        dns.setTxt("_yourhrm-verify." + domain, token);
        dns.setTxt(domain, "v=spf1 include:_spf.google.com include:_spf.yourhrm.vn ~all");
        mvc.perform(post(BASE + "/sender-domain/check").with(as(a.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.senderDomain.status").value("PENDING"))
                .andExpect(jsonPath("$.senderDomain.records[0].found").value(true))
                .andExpect(jsonPath("$.senderDomain.records[1].found").value(true))
                .andExpect(jsonPath("$.senderDomain.records[2].found").value(false))
                .andExpect(jsonPath("$.senderDomain.lastError").value(
                        "Missing: CNAME yhrm1._domainkey." + domain + " -> yhrm1._domainkey.yourhrm.vn"));
        assertThat(send(a.tenant())).satisfies(m -> {
            assertThat(m.fromAddress()).isNull();
            assertThat(m.senderName()).isEqualTo("Acme HR");
        });

        dns.setCname("yhrm1._domainkey." + domain, "yhrm1._domainkey.yourhrm.vn");
        mvc.perform(post(BASE + "/sender-domain/check").with(as(a.owner())))
                .andExpect(jsonPath("$.senderDomain.status").value("VERIFIED"))
                .andExpect(jsonPath("$.senderDomain.verifiedAt").isNotEmpty());
        assertThat(send(a.tenant()).fromAddress()).isEqualTo("hr@" + domain);

        // the nightly re-check: the DKIM record went away → FAILED, platform From again, platform audit
        dns.setCname("yhrm1._domainkey." + domain, null);
        mvc.perform(post("/api/v1/platform/ops/domains/recheck").with(asOperator(UUID.randomUUID(), "PLATFORM_OPS")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.changes[?(@.name == '" + domain + "')].to").value("FAILED"));
        assertThat(send(a.tenant()).fromAddress()).isNull();
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.platform_audit_event where tenant_id = ? and action = 'SENDER_DOMAIN_STATUS'""",
                Integer.class, a.tenant())).isEqualTo(1);
    }

    @Test
    void aCustomDomainIsVerifiedThenServedWithAPlatformCertificate() throws Exception {
        Admin a = admin("wlc");
        String host = "hr." + a.slug() + ".example.vn";

        mvc.perform(put(BASE + "/custom-domain").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hostname\":\"example.vn\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("custom-domain-apex"));
        mvc.perform(put(BASE + "/custom-domain").with(as(a.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hostname\":\"x.yourhrm.vn\"}"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("domain-of-the-platform"));
        String body = mvc.perform(put(BASE + "/custom-domain").with(as(a.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"hostname\":\"" + host + "\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customDomainSettings.status").value("PENDING"))
                .andExpect(jsonPath("$.customDomainSettings.certStatus").value("NONE"))
                .andExpect(jsonPath("$.customDomainSettings.records[1].value").value("edge.yourhrm.vn"))
                .andReturn().getResponse().getContentAsString();
        String token = json.readTree(body).path("customDomainSettings").path("records").get(0).path("value")
                .asString();

        // pending: the edge must not issue, the host is unknown
        mvc.perform(get("/api/v1/public/edge/domain-check").param("domain", host)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/tenant-host").param("host", host)).andExpect(status().isNotFound());

        dns.setTxt("_yourhrm-verify." + host, token);
        dns.setCname(host, "edge.yourhrm.vn");
        mvc.perform(post(BASE + "/custom-domain/check").with(as(a.owner())))
                .andExpect(jsonPath("$.customDomainSettings.status").value("VERIFIED"))
                .andExpect(jsonPath("$.customDomainSettings.certStatus").value("PENDING"));
        mvc.perform(get("/api/v1/public/edge/domain-check").param("domain", host.toUpperCase()))
                .andExpect(status().isOk());
        // the default host is the edge's wildcard certificate, never on-demand
        mvc.perform(get("/api/v1/public/edge/domain-check").param("domain", a.slug() + ".yourhrm.vn"))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/public/tenant-host").param("host", host))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.slug").value(a.slug()))
                .andExpect(jsonPath("$.custom").value(true));

        // the edge obtained the certificate: ACTIVE; close to expiry: EXPIRING
        dns.setCertificate(host, Instant.now().plus(Duration.ofDays(80)));
        mvc.perform(post(BASE + "/custom-domain/check").with(as(a.owner())))
                .andExpect(jsonPath("$.customDomainSettings.status").value("ACTIVE"))
                .andExpect(jsonPath("$.customDomainSettings.certStatus").value("ISSUED"))
                .andExpect(jsonPath("$.customDomainSettings.activatedAt").isNotEmpty());
        dns.setCertificate(host, Instant.now().plus(Duration.ofDays(5)));
        mvc.perform(post(BASE + "/custom-domain/check").with(as(a.owner())))
                .andExpect(jsonPath("$.customDomainSettings.certStatus").value("EXPIRING"));

        // another tenant cannot claim the host; the add-on off closes the host
        Admin other = admin("wlc2");
        mvc.perform(put(BASE + "/custom-domain").with(as(other.owner())).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"hostname\":\"" + host + "\"}"))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("custom-domain-taken"));
        TestEntitlements.set(a.tenant(), "addon.custom_domain", Access.NONE);
        try {
            mvc.perform(get("/api/v1/public/edge/domain-check").param("domain", host))
                    .andExpect(status().isNotFound());
            mvc.perform(get("/api/v1/public/tenant-host").param("host", host)).andExpect(status().isNotFound());
            mvc.perform(post(BASE + "/custom-domain/check").with(as(a.owner())))
                    .andExpect(status().isForbidden())
                    .andExpect(jsonPath("$.code").value("feature-not-entitled"));
        } finally {
            TestEntitlements.set(a.tenant(), "addon.custom_domain", Access.ENABLED);
        }

        // the CNAME removed: the nightly re-check fails the domain and the edge stops renewing
        dns.setCname(host, null);
        mvc.perform(post("/api/v1/platform/ops/domains/recheck").with(asOperator(UUID.randomUUID(), "PLATFORM_OPS")))
                .andExpect(status().isOk());
        mvc.perform(get(BASE).with(as(a.viewer())))
                .andExpect(jsonPath("$.customDomainSettings.status").value("FAILED"))
                .andExpect(jsonPath("$.customDomainSettings.lastError").value("Missing: CNAME " + host
                        + " -> edge.yourhrm.vn"));
        mvc.perform(get("/api/v1/public/edge/domain-check").param("domain", host)).andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/platform/ops/domains").with(asOperator(UUID.randomUUID(), "PLATFORM_OPS")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.name == '" + host + "')].status").value("FAILED"));

        mvc.perform(delete(BASE + "/custom-domain").with(as(a.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.customDomainSettings").doesNotExist());
    }

    /** Queues and sends one e-mail of {@code tenant}; returns what the relay got. */
    MailTransport.OutgoingMail send(UUID tenant) throws Exception {
        List<MailTransport.OutgoingMail> sent = new CopyOnWriteArrayList<>();
        String to = "x-" + Ids.newId() + "@acme.vn";
        ObjectProvider<MailTransport> t = new StaticListableBeanFactory(Map.of("t", (MailTransport) m -> {
            sent.add(m);
            return "prov-" + UUID.randomUUID();
        })).getBeanProvider(MailTransport.class);
        ObjectProvider<EmailAttachments> none = new StaticListableBeanFactory().getBeanProvider(EmailAttachments.class);
        MailWorker worker = new MailWorker(mailStore, mail, t, none, quotas, json, saasTx, 1, Duration.ofSeconds(1),
                "YourHRM", whiteLabel);
        TenantContext.callWith(new TenantContext(tenant, null, "wl-it", "wl-it", null),
                () -> mail.enqueue(Ids.newId(), to, "Hello", "Hi", "TEXT", null));
        worker.drain(20);
        return sent.stream().filter(m -> m.to().equals(to)).findFirst().orElseThrow();
    }
}
