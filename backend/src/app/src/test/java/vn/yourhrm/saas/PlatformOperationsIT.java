package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.LEGAL_AUTHOR;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import com.jayway.jsonpath.JsonPath;
import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.atomic.AtomicInteger;
import org.hamcrest.Matchers;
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
import vn.yourhrm.saas.internal.infra.SaasDb;
import vn.yourhrm.saas.internal.infra.mail.MailStore;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.delivery.EmailAttachments;
import vn.yourhrm.shared.common.delivery.TenantNotices;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Platform operations (EP-SAAS-10, US-SAAS-033/035/036/037/055/056/058): release rings and toggles, quotas, release
 * and maintenance notices with their tenant notification, legal-pack notices, support tickets with an SLA clock,
 * system e-mail under the tenant's name through the job monitor, provenance of LPS values, the initial-pack seed and
 * translation bundles.
 */
class PlatformOperationsIT extends IntegrationTest {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    final UUID ops = Ids.newId();
    final UUID author = Ids.newId();

    @Autowired
    List<BusConsumer> consumers;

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

    TestUser admin(UUID tenant) {
        TestUser u = FIX.user(tenant, "ops-" + Ids.newId().toString().substring(24) + "@test.local");
        FIX.assign(u, FIX.role(tenant, "OPS_" + Ids.newId().toString().substring(24).toUpperCase(), false,
                SaasPermissions.JOB_VIEW, SaasPermissions.JOB_UPDATE, SaasPermissions.FEATURE_TOGGLE_UPDATE,
                SaasPermissions.SUPPORT_TICKET_VIEW, SaasPermissions.SUPPORT_TICKET_CREATE,
                SaasPermissions.MAIL_SETTINGS_VIEW, SaasPermissions.MAIL_SETTINGS_UPDATE,
                SaasPermissions.LEGAL_PARAM_VIEW, SaasPermissions.RELEASE_NOTICE_VIEW),
                "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return u;
    }

    static String sfx() {
        return Ids.newId().toString().substring(24);
    }

    // ------------------------------------------------------------------ rings, toggles, quotas (US-071..075)

    @Test
    void ringsAndQuotasAreSetByOperatorsWithAReasonAndAudited() throws Exception {
        UUID tenant = FIX.tenant("ops-ring-" + sfx());
        TestUser user = admin(tenant);

        mvc.perform(get("/api/v1/platform/ops/tenants/" + tenant + "/toggles").with(asOperator(ops)))
                .andExpect(status().isForbidden());
        mvc.perform(get("/api/v1/saas/me/toggles").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ring").value("GENERAL"));
        mvc.perform(put("/api/v1/platform/ops/tenants/" + tenant + "/ring").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ring\":\"PILOT\"}"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(put("/api/v1/platform/ops/tenants/" + tenant + "/ring").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"ring\":\"PILOT\",\"reason\":\"pilot\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ring").value("PILOT"));
        mvc.perform(get("/api/v1/saas/me/toggles").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.ring").value("PILOT"));
        mvc.perform(put("/api/v1/saas/me/toggles/no.such.toggle").with(as(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"optIn\":true}"))
                .andExpect(status().isNotFound());

        String q = "/api/v1/platform/ops/tenants/" + tenant + "/quotas";
        mvc.perform(get(q).with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.key=='quota.emails_per_minute')].limit").value(60))
                .andExpect(jsonPath("$[?(@.key=='quota.emails_per_minute')].source").value("DEFAULT"));
        mvc.perform(put(q + "/quota.emails_per_minute").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"limit\":5}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("reason-required"));
        mvc.perform(put(q + "/quota.emails_per_minute").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"limit\":5,\"reason\":\"burst\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.key=='quota.emails_per_minute')].limit").value(5))
                .andExpect(jsonPath("$[?(@.key=='quota.emails_per_minute')].source").value("OPERATOR"));
        mvc.perform(put(q + "/quota.nope").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"limit\":5,\"reason\":\"x\"}"))
                .andExpect(status().isNotFound());
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.platform_audit_event where tenant_id = ? and action in
                       ('tenant.ReleaseRingChanged', 'tenant.QuotaChanged')""", Long.class, tenant)).isGreaterThanOrEqualTo(2L);
    }

    // ------------------------------------------------------------------ notices (US-073, US-033)

    @Test
    void noticesNeedThreeWorkingDaysAcknowledgedWarningsAndReachTenantAdmins() throws Exception {
        UUID tenant = FIX.tenant("ops-notice-" + sfx());
        TestUser user = admin(tenant);
        Instant soon = Instant.now().plus(1, ChronoUnit.DAYS);
        Instant later = LocalDate.now(VN).plusDays(20).atTime(14, 0).atZone(VN).toInstant();

        UUID tooLate = notice("RELEASE_NOTE", soon, null);
        mvc.perform(post("/api/v1/platform/ops/notices/" + tooLate + "/publish").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("notice-too-late"));

        UUID window = notice("MAINTENANCE", later, later.plus(Duration.ofHours(2)));
        mvc.perform(post("/api/v1/platform/ops/notices/" + window + "/publish").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("warnings-not-acknowledged"));
        mvc.perform(post("/api/v1/platform/ops/notices/" + window + "/publish").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"acknowledgeWarnings\":true}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PUBLISHED"))
                .andExpect(jsonPath("$.warnings", Matchers.hasItem("OUTSIDE_QUIET_HOURS")));
        mvc.perform(get("/api/v1/saas/notices").with(as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id=='" + window + "')].kind").value("MAINTENANCE"));
        // the user dismisses the banner once, for every device; a draft cannot be acknowledged
        mvc.perform(post("/api/v1/saas/notices/" + window + "/acknowledge").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0]").value(window.toString()));
        mvc.perform(post("/api/v1/saas/notices/" + window + "/acknowledge").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1));
        mvc.perform(get("/api/v1/saas/notices/acknowledged").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0]").value(window.toString()));
        mvc.perform(post("/api/v1/saas/notices/" + tooLate + "/acknowledge").with(as(user)))
                .andExpect(status().isNotFound());
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.outbox_event where event_type = 'saas.ReleaseNoticePublished'
                   and aggregate_id = ?""", Long.class, window)).isEqualTo(1L);

        // the tenant consumer notifies the holders of saas.release_notice.view (in-app + e-mail)
        BusEvent release = event("saas.ReleaseNoticePublished", tenant, window, """
                {"noticeId":"%s","kind":"MAINTENANCE","titleVi":"Bảo trì","titleEn":"Maintenance","startsAt":"%s"}"""
                .formatted(window, later));
        deliver(tenant, "saas.ReleaseNoticeNotice", release);
        deliver(tenant, "saas.ReleaseNoticeNotice", release);      // inbox dedupe
        assertThat(notifications(tenant, user, TenantNotices.RELEASE_NOTICE_PUBLISHED)).isEqualTo(1L);

        // a published legal pack: impact and lead time (NFR-SAAS-016) to the LPS viewers
        LocalDate eff = LocalDate.now(VN).plusDays(10);
        BusEvent pack = event("saas.LegalPackPublished", tenant, Ids.newId(), """
                {"packVersion":%d,"effectiveDate":"%s","changedKeys":["IT.KEY"],"publishedAt":"%s"}"""
                .formatted(424242, eff, Instant.now()));
        deliver(tenant, "saas.LegalPackNotice", pack);
        assertThat(notifications(tenant, user, TenantNotices.LEGAL_PACK_PUBLISHED)).isEqualTo(1L);

        mvc.perform(post("/api/v1/platform/ops/notices/" + tooLate + "/cancel").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CANCELLED"));
    }

    UUID notice(String kind, Instant start, Instant end) throws Exception {
        String body = mvc.perform(post("/api/v1/platform/ops/notices").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"kind":"%s","versionLabel":"IT","titleVi":"Thông báo","titleEn":"Notice",
                                 "bodyVi":"Nội dung","bodyEn":"Body","startsAt":"%s","endsAt":%s}"""
                                .formatted(kind, start, end == null ? "null" : "\"" + end + "\"")))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    // ------------------------------------------------------------------ support (US-074)

    @Test
    void supportTicketCarriesContextAndAnSlaClock() throws Exception {
        UUID tenant = FIX.tenant("ops-sup-" + sfx());
        TestUser user = admin(tenant);
        String body = mvc.perform(post("/api/v1/saas/support-tickets").with(as(user))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"severity":"S2","moduleCode":"pay","subject":"Run stuck","description":"Help",
                                 "locale":"vi-VN","context":{"page":"/payroll/runs","appVersion":"1.2",
                                 "password":"secret"}}"""))
                .andExpect(status().isCreated())
                .andExpect(jsonPath("$.ticket.ticketNo", Matchers.startsWith("SUP-")))
                .andExpect(jsonPath("$.ticket.status").value("OPEN"))
                .andExpect(jsonPath("$.ticket.context.page").value("/payroll/runs"))
                .andExpect(jsonPath("$.ticket.context.password").doesNotExist())
                .andExpect(jsonPath("$.firstResponseBreached").value(false))
                .andReturn().getResponse().getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(body, "$.ticket.id"));
        Instant created = Instant.parse(JsonPath.read(body, "$.ticket.createdAt"));
        Instant due = Instant.parse(JsonPath.read(body, "$.ticket.firstResponseDueAt"));
        assertThat(Duration.between(created, due)).isEqualTo(Duration.ofHours(4));

        mvc.perform(post("/api/v1/saas/support-tickets").with(as(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"severity\":\"S9\",\"moduleCode\":\"pay\",\"subject\":\"x\",\"description\":\"y\"}"))
                .andExpect(status().isUnprocessableContent());
        mvc.perform(get("/api/v1/platform/support/tickets").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[?(@.ticket.id=='" + id + "')]").isNotEmpty());
        mvc.perform(post("/api/v1/platform/support/tickets/" + tenant + "/" + id + "/respond")
                        .with(asOperator(ops, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"WAITING_CUSTOMER\",\"comment\":\"Which run?\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.status").value("WAITING_CUSTOMER"))
                .andExpect(jsonPath("$.ticket.firstResponseAt").isNotEmpty());
        mvc.perform(post("/api/v1/saas/support-tickets/" + id + "/comments").with(as(user))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"body\":\"Run 2026-11\"}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.ticket.status").value("IN_PROGRESS"))
                .andExpect(jsonPath("$.events.length()").value(Matchers.greaterThanOrEqualTo(3)));
        assertThat(notifications(tenant, user, TenantNotices.SUPPORT_TICKET_UPDATED)).isEqualTo(1L);

        TestUser other = admin(FIX.tenant("ops-sup2-" + sfx()));
        mvc.perform(get("/api/v1/saas/support-tickets/" + id).with(as(other))).andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ e-mail + job monitor (US-058, US-071)

    @Test
    void systemMailGoesOutUnderTheTenantNameWithinItsQuotaAndFailuresShowInTheJobMonitor() throws Exception {
        UUID tenant = FIX.tenant("ops-mail-" + sfx());
        TestUser user = admin(tenant);
        mvc.perform(get("/api/v1/saas/mail-settings").with(as(user)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.configured").value(false));
        mvc.perform(put("/api/v1/saas/mail-settings").with(as(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"ACME HR\",\"replyTo\":\"hr@acme.vn\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.displayName").value("ACME HR"));
        mvc.perform(put("/api/v1/saas/mail-settings").with(as(user)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"displayName\":\"ACME\",\"replyTo\":\"not-an-address\"}"))
                .andExpect(status().isUnprocessableContent());

        mvc.perform(put("/api/v1/platform/ops/tenants/" + tenant + "/quotas/quota.emails_per_minute")
                        .with(asOperator(ops, PLATFORM_OPS)).contentType(MediaType.APPLICATION_JSON)
                        .content("{\"limit\":1,\"reason\":\"IT\"}"))
                .andExpect(status().isOk());
        List<MailTransport.OutgoingMail> sent = new java.util.concurrent.CopyOnWriteArrayList<>();
        AtomicInteger n = new AtomicInteger();
        MailWorker ok = worker((MailTransport) m -> {
            sent.add(m);
            return "prov-" + n.incrementAndGet() + "-" + tenant;
        });
        UUID first = in(tenant, () -> mail.enqueue(Ids.newId(), "a@acme.vn", "Hello", "<p>Hi</p>", "HTML", null));
        UUID second = in(tenant, () -> mail.enqueue(Ids.newId(), "b@acme.vn", "Hello", "Hi", "TEXT", null));
        ok.drain(10);
        List<MailTransport.OutgoingMail> mine = sent.stream().filter(m -> m.to().endsWith("@acme.vn")).toList();
        assertThat(mine).hasSize(1);
        assertThat(mine.getFirst().senderName()).isEqualTo("ACME HR");
        assertThat(mine.getFirst().replyTo()).isEqualTo("hr@acme.vn");
        assertThat(ADMIN.queryForList("select state from saas.job where id in (?, ?)", String.class, first, second))
                .containsExactlyInAnyOrder("SUCCEEDED", "READY");
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.mail_message where tenant_id = ? and status = 'SENT' and body is null""",
                Long.class, tenant)).isEqualTo(1L);

        // a permanent failure: DEAD, visible to the tenant, retried and cancelled from the job monitor
        UUID tenant2 = FIX.tenant("ops-mail2-" + sfx());
        TestUser user2 = admin(tenant2);
        MailWorker failing = worker((MailTransport) m -> {
            throw new MailTransport.PermanentFailure("550 no such user", null);
        });
        UUID job = in(tenant2, () -> mail.enqueue(Ids.newId(), "x@nowhere.vn", "S", "B", "TEXT", null));
        failing.drain(10);
        assertThat(ADMIN.queryForObject("select state from saas.job where id = ?", String.class, job))
                .isEqualTo("DEAD");
        mvc.perform(get("/api/v1/saas/jobs").with(as(user2)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.jobs[?(@.id=='" + job + "')].state").value("DEAD"))
                .andExpect(jsonPath("$.jobs[?(@.id=='" + job + "')].retryable").value(true));
        mvc.perform(get("/api/v1/saas/jobs").with(as(user)))
                .andExpect(jsonPath("$.jobs[?(@.id=='" + job + "')]").isEmpty());
        mvc.perform(post("/api/v1/saas/jobs/" + job + "/retry").with(as(user2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("READY"));
        assertThat(ADMIN.queryForObject("select status from saas.mail_message where tenant_id = ? ", String.class,
                tenant2)).isEqualTo("QUEUED");
        mvc.perform(post("/api/v1/saas/jobs/" + job + "/cancel").with(as(user2)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.state").value("CANCELLED"));
        assertThat(ADMIN.queryForObject("select status from saas.mail_message where tenant_id = ? ", String.class,
                tenant2)).isEqualTo("CANCELLED");

        // bounce reported by the relay
        String provider = "prov-1-" + tenant;
        mvc.perform(post("/api/v1/platform/ops/mail/bounces").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"providerMessageId\":\"" + provider + "\",\"reason\":\"mailbox full\"}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("BOUNCED"));
    }

    MailWorker worker(MailTransport transport) {
        ObjectProvider<MailTransport> t = new StaticListableBeanFactory(Map.of("t", transport))
                .getBeanProvider(MailTransport.class);
        ObjectProvider<EmailAttachments> none = new StaticListableBeanFactory().getBeanProvider(EmailAttachments.class);
        return new MailWorker(mailStore, mail, t, none, quotas, json, saasTx, 1, Duration.ofSeconds(1), "YourHRM",
                new StaticListableBeanFactory().getBeanProvider(
                        vn.yourhrm.saas.internal.application.whitelabel.WhiteLabelService.class));
    }

    // ------------------------------------------------------------------ LPS: provenance, seed, multi-contract

    @Test
    void provenanceShowsThePackAndOverrideValuesAResultUsed() throws Exception {
        String key = "IT.OPS_" + sfx().toUpperCase() + ".RATE";
        ADMIN.update("""
                insert into saas.legal_param_definition (param_key, domain_code, value_type, scalar_type, override_rule,
                       override_scope, description_vi, description_en)
                values (?, 'IT', 'SCALAR', 'RATE', 'ANY', 'TENANT', 'IT', 'IT')""", key);
        long version = ADMIN.queryForObject(
                "select coalesce(max(pack_version), 0) + 1 from saas.legal_param_pack where pack_code = 'VN'",
                Long.class);
        UUID pack = Ids.newId();
        ADMIN.update("""
                insert into saas.legal_param_pack (id, pack_code, pack_version, title, legal_references)
                values (?, 'VN', ?, 'IT provenance', '[{"doc":"IT"}]'::jsonb)""", pack, version);
        ADMIN.update("""
                insert into saas.legal_param_value (id, pack_id, param_key, valid_from, value_num, legal_ref)
                values (?, ?, ?, date '2025-01-01', 0.08, 'Art. IT')""", Ids.newId(), pack, key);
        ADMIN.update("""
                update saas.legal_param_pack set status = 'SUPERSEDED', published_at = now() - interval '1 day',
                       content_sha256 = 'it' where id = ?""", pack);

        UUID tenant = FIX.tenant("ops-prov-" + sfx());
        TestUser user = admin(tenant);
        UUID set = Ids.newId();
        ADMIN.update("""
                insert into saas.legal_param_override_set (tenant_id, id, override_version, status, activated_at)
                values (?, ?, 7, 'SUPERSEDED', now() - interval '1 day')""", tenant, set);
        ADMIN.update("""
                insert into saas.legal_param_override (tenant_id, override_set_id, param_key, valid_from, value_num,
                       justification) values (?, ?, ?, date '2025-06-01', 0.10, 'Collective agreement')""",
                tenant, set, key);

        String url = "/api/v1/saas/legal-parameters/provenance?packVersion=" + version + "&keys=" + key;
        mvc.perform(get(url + "&asOf=2025-03-01").with(as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packId").value(pack.toString()))
                .andExpect(jsonPath("$.values[0].source").value("PACK"))
                .andExpect(jsonPath("$.values[0].legalRef").value("Art. IT"));
        mvc.perform(get(url + "&overrideVersion=7&asOf=2025-07-01").with(as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.overrideVersion").value(7))
                .andExpect(jsonPath("$.values[0].source").value("OVERRIDE"))
                .andExpect(jsonPath("$.values[0].value").value(0.10))
                .andExpect(jsonPath("$.values[0].statutoryValue").value(0.08))
                .andExpect(jsonPath("$.values[0].justification").value("Collective agreement"));
        mvc.perform(get(url + "&overrideVersion=7&asOf=2025-07-01&format=csv").with(as(user)))
                .andExpect(status().isOk())
                .andExpect(content().string(Matchers.containsString(key)));
        mvc.perform(get("/api/v1/saas/legal-parameters/provenance?packVersion=999999&asOf=2025-01-01").with(as(user)))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/legal-parameters/keys/" + key + "/history").with(as(user)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packs[?(@.packVersion==" + version + ")].status").value("SUPERSEDED"))
                .andExpect(jsonPath("$.overrides[0].overrideVersion").value(7));
        // another tenant does not see the override set
        TestUser other = admin(FIX.tenant("ops-prov2-" + sfx()));
        mvc.perform(get(url + "&overrideVersion=7&asOf=2025-07-01").with(as(other)))
                .andExpect(status().isNotFound());
    }

    @Test
    void initialPackSeedLoadsIntoADraftIdempotentlyAndTheMultiContractRuleIsValidated() throws Exception {
        String created = mvc.perform(post("/api/v1/platform/legal-packs").with(asOperator(author, LEGAL_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"title":"IT seed %s","legalReferences":[{"doc":"[verify-legal]"}],
                                 "copyFromCurrent":false}""".formatted(sfx())))
                .andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID pack = UUID.fromString(JsonPath.read(created, "$.id"));
        mvc.perform(post("/api/v1/platform/legal-packs/" + pack + "/seed?seed=vn-initial-2026")
                        .with(asOperator(author, PLATFORM_OPS)))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/platform/legal-packs/" + pack + "/seed?seed=vn-initial-2026")
                        .with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valuesAdded", Matchers.greaterThan(50)))
                .andExpect(jsonPath("$.conflictingKeys").isEmpty());
        assertThat(ADMIN.queryForObject("""
                select count(*) from saas.legal_param_value where pack_id = ? and legal_ref like '[verify-legal]%'""",
                Long.class, pack)).isGreaterThan(50L);
        mvc.perform(post("/api/v1/platform/legal-packs/" + pack + "/seed?seed=vn-initial-2026")
                        .with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valuesAdded").value(0));
        mvc.perform(post("/api/v1/platform/legal-packs/" + pack + "/seed?seed=nope")
                        .with(asOperator(author, LEGAL_AUTHOR)))
                .andExpect(status().isNotFound());
        mvc.perform(post("/api/v1/platform/legal-packs/" + pack + "/values").with(asOperator(author, LEGAL_AUTHOR))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"key":"insurance.multi_contract_rule","validFrom":"2027-01-01",
                                 "value":{"SI":"ALL_OF_THEM","HI":"FIRST_CONTRACT","UI":"FIRST_CONTRACT",
                                 "OA_OD":"EACH_EMPLOYER"},"legalRef":"[verify-legal]"}"""))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-value"));
    }

    // ------------------------------------------------------------------ translation bundles (US-055/056)

    @Test
    void translationBundlesExportAndImportKeepingPlaceholders() throws Exception {
        String bundle = mvc.perform(get("/api/v1/platform/i18n/bundles/saas").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.module").value("saas"))
                .andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> withPlaceholder = JsonPath.read(bundle,
                "$.entries[?(@.sourceEn =~ /.*\\{[a-zA-Z]+\\}.*/)]");
        assertThat(withPlaceholder).isNotEmpty();
        Map<String, Object> e = withPlaceholder.getFirst();
        String key = (String) e.get("key");
        String vi = (String) e.get("sourceVi");
        String en = (String) e.get("sourceEn");
        mvc.perform(post("/api/v1/platform/i18n/bundles/saas").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("importRef", "IT-1", "entries", List.of(
                                Map.of("key", key, "vi", "Đã sửa", "en", "Fixed"))))))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-bundle"));
        mvc.perform(post("/api/v1/platform/i18n/bundles/saas").with(asOperator(ops, PLATFORM_OPS))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(json.writeValueAsString(Map.of("importRef", "IT-2", "entries", List.of(
                                Map.of("key", key, "vi", vi + " (đã duyệt)", "en", en + " (reviewed)"))))))
                .andExpect(status().isOk()).andExpect(jsonPath("$.stored").value(1));
        mvc.perform(get("/api/v1/platform/i18n/bundles/saas").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(jsonPath("$.entries[?(@.key=='" + key + "')].reviewed").value(true))
                .andExpect(jsonPath("$.entries[?(@.key=='" + key + "')].en").value(en + " (reviewed)"));
        mvc.perform(get("/api/v1/platform/i18n/bundles/xyz").with(asOperator(ops, PLATFORM_OPS)))
                .andExpect(status().isNotFound());
    }

    // ------------------------------------------------------------------ helpers

    BusConsumer consumer(String name) {
        return consumers.stream().filter(c -> c.name().equals(name)).findFirst().orElseThrow();
    }

    static BusEvent event(String type, UUID tenant, UUID aggregate, String payload) {
        return new BusEvent(Ids.newId(), type, 1, "saas", tenant, null, "it", aggregate, Instant.now(),
                LocalDate.now(VN), "it", false, true, payload);
    }

    static long notifications(UUID tenant, TestUser user, String eventCode) {
        return ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and recipient_user_id = ?
                   and event_code = ?""", Long.class, tenant, user.userId(), eventCode);
    }

    static <T> T in(UUID tenant, java.util.concurrent.Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "ops-it", "ops-it", null), op);
    }

    void deliver(UUID tenant, String consumerName, BusEvent event) throws Exception {
        in(tenant, () -> {
            consumer(consumerName).handle(event);
            return null;
        });
    }
}
