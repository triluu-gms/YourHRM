package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.containsString;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.saas.internal.application.bus.DeliveryWorker;
import vn.yourhrm.saas.internal.application.bus.OutboxRelay;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.LoginMode;
import vn.yourhrm.saas.internal.domain.identity.IdentityProvider.SecurityEvent;
import vn.yourhrm.saas.internal.infra.identity.InMemoryIdentityProvider;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Identity and access as users see it (EP-SAAS-04, US-SAAS-022..029) against the in-memory identity provider:
 * policy validated, stored, pushed and audited; MFA required by Core's privileged roles; login following the Core user
 * status through the bus ({@code core.UserStatusChanged}), with the leaver switched to e-mail OTP (or disabled without
 * a personal e-mail); forced logout and "log out everywhere"; MFA reset with step-up; bulk ESS activation that never
 * issues anything without an e-mail (R3-05); the security report and its CSV export.
 */
class IdentityAccessIT extends IntegrationTest {

    private static final String[] SAAS_IDENTITY = {SaasPermissions.IDENTITY_POLICY_VIEW,
            SaasPermissions.IDENTITY_POLICY_UPDATE, SaasPermissions.USER_SESSION_REVOKE, SaasPermissions.USER_MFA_RESET,
            SaasPermissions.ESS_ACTIVATION_VIEW, SaasPermissions.ESS_ACTIVATION_EXECUTE,
            SaasPermissions.SECURITY_REPORT_VIEW, SaasPermissions.SECURITY_REPORT_EXPORT};

    @Autowired
    InMemoryIdentityProvider idp;

    @Autowired
    OutboxRelay relay;

    @Autowired
    DeliveryWorker worker;

    UUID tenant;
    TestUser admin;

    @BeforeEach
    void setUp() {
        tenant = FIX.tenant("idn");
        admin = FIX.owner(tenant);
        UUID role = FIX.role(tenant, "IDENTITY_ADMIN", false, SAAS_IDENTITY);
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        idp.member(tenant, admin.identityId());
    }

    @Test
    void passwordPolicyIsValidatedStoredPushedAndAudited() throws Exception {
        mvc.perform(get("/api/v1/saas/identity/policy").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.defaults").value(true))
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.policy.passwordMinLength").value(10))
                .andExpect(jsonPath("$.policy.passwordHistory").value(5))
                .andExpect(jsonPath("$.policy.lockoutMaxFailures").value(5))
                .andExpect(jsonPath("$.policy.sessionIdleMinutes").value(30))
                .andExpect(jsonPath("$.privilegedRoles", org.hamcrest.Matchers.hasItem("TENANT_OWNER")));

        mvc.perform(put("/api/v1/saas/identity/policy").with(as(admin)).param("version", "0")
                        .contentType(MediaType.APPLICATION_JSON).content(policy(6, 30, 10)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.violations.passwordMinLength").exists());
        mvc.perform(put("/api/v1/saas/identity/policy").with(as(admin)).param("version", "0")
                        .contentType(MediaType.APPLICATION_JSON).content(policy(12, 600, 8)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.violations.sessionIdleMinutes").exists());

        mvc.perform(put("/api/v1/saas/identity/policy").with(as(admin)).param("version", "0")
                        .contentType(MediaType.APPLICATION_JSON).content(policy(12, 20, 8)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(0))
                .andExpect(jsonPath("$.defaults").value(false))
                .andExpect(jsonPath("$.syncStatus").value("SYNCED"));
        assertThat(idp.policy(tenant)).hasValueSatisfying(p -> {
            assertThat(p.passwordMinLength()).isEqualTo(12);
            assertThat(p.sessionIdleMinutes()).isEqualTo(20);
        });
        // stale version
        mvc.perform(put("/api/v1/saas/identity/policy").with(as(admin)).param("version", "5")
                        .contentType(MediaType.APPLICATION_JSON).content(policy(14, 20, 8)))
                .andExpect(status().isConflict());

        // Keycloak down: the policy is kept, marked FAILED, and pushed again on request
        idp.failPolicyPush(tenant, true);
        mvc.perform(put("/api/v1/saas/identity/policy").with(as(admin)).param("version", "0")
                        .contentType(MediaType.APPLICATION_JSON).content(policy(14, 20, 8)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.version").value(1))
                .andExpect(jsonPath("$.syncStatus").value("FAILED"));
        assertThat(idp.policy(tenant).orElseThrow().passwordMinLength()).isEqualTo(12);
        idp.failPolicyPush(tenant, false);
        mvc.perform(post("/api/v1/saas/identity/policy/push").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.syncStatus").value("SYNCED"));
        assertThat(idp.policy(tenant).orElseThrow().passwordMinLength()).isEqualTo(14);

        // changes land in Core's audit store (row audit) and the identity action log
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and object_schema = 'saas'
                   and object_type = 'identity_policy'""", Integer.class, tenant)).isGreaterThanOrEqualTo(2);
        assertThat(ADMIN.queryForList("""
                select outcome from saas.identity_action where tenant_id = ? and action = 'POLICY_PUSHED'
                 order by occurred_at, id""", String.class, tenant)).containsExactly("DONE", "FAILED", "DONE");
    }

    @Test
    void mfaIsRequiredForPrivilegedRolesAndResetNeedsStepUp() throws Exception {
        TestUser clerk = FIX.user(tenant, "clerk-" + sfx());
        FIX.assign(clerk, FIX.role(tenant, "VIEWER_" + sfx().toUpperCase(), false, "core.user.view"), "TENANT",
                List.of(), true, TestFixtures.EPOCH, null);
        idp.member(tenant, clerk.identityId());

        mvc.perform(post("/api/v1/saas/identity/mfa/enforce").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.required").value(1));
        assertThat(idp.user(admin.identityId()).mfaRequired).isTrue();          // TENANT_OWNER is privileged
        assertThat(idp.user(clerk.identityId()).mfaRequired).isFalse();

        // the tenant adds the clerk's role to the MFA roles: enforced right after the policy change
        String role = ADMIN.queryForObject("""
                select r.code from core.role r join core.role_assignment a on a.role_id = r.id and a.tenant_id = r.tenant_id
                 where a.user_id = ?""", String.class, clerk.userId());
        mvc.perform(put("/api/v1/saas/identity/policy").with(as(admin)).param("version", "0")
                        .contentType(MediaType.APPLICATION_JSON)
                        .content(policy(10, 30, 10).replace("\"mfaExtraRoleCodes\":[]",
                                "\"mfaExtraRoleCodes\":[\"" + role + "\"]")))
                .andExpect(status().isOk());
        assertThat(idp.user(clerk.identityId()).mfaRequired).isTrue();

        // reset without step-up is refused; with a fresh MFA authentication it removes the enrolment
        idp.user(clerk.identityId()).mfaEnrolled = true;
        mvc.perform(post("/api/v1/saas/identity/users/" + clerk.userId() + "/mfa/reset").with(as(admin)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("step-up-required"));
        assertThat(idp.user(clerk.identityId()).mfaEnrolled).isTrue();
        mvc.perform(post("/api/v1/saas/identity/users/" + clerk.userId() + "/mfa/reset").with(stepUp(admin)))
                .andExpect(status().isOk());
        assertThat(idp.user(clerk.identityId()).mfaEnrolled).isFalse();
        assertThat(ADMIN.queryForObject("""
                select detail ->> 'stepUp' from saas.identity_action where tenant_id = ? and action = 'MFA_RESET'
                   and target_user_account_id = ?""", String.class, tenant, clerk.userId())).startsWith("acr=2");
    }

    @Test
    void loginFollowsCoreUserStatusThroughTheBus() throws Exception {
        TestUser worker1 = FIX.user(tenant, "w1-" + sfx());
        InMemoryIdentityProvider.User kc = idp.member(tenant, worker1.identityId());
        kc.sessions = 2;

        mvc.perform(post("/api/v1/core/users/" + worker1.userId() + "/deactivate").with(as(admin)))
                .andExpect(status().isOk());
        deliver();
        assertThat(kc.enabled).isFalse();
        assertThat(kc.sessions).isZero();
        assertThat(actions(worker1.userId())).contains("LOGIN_DISABLED");

        mvc.perform(post("/api/v1/core/users/" + worker1.userId() + "/activate").with(as(admin)))
                .andExpect(status().isOk());
        deliver();
        assertThat(kc.enabled).isTrue();
        assertThat(actions(worker1.userId())).contains("LOGIN_ENABLED");

        // former employee with a personal e-mail on file: e-mail OTP only, password removed, sessions ended (OD-8)
        PeopleFixtures people = new PeopleFixtures(ADMIN, FIX);
        UUID person = people.person(tenant, "Nguyễn", "Leaver", LocalDate.of(1990, 1, 1));
        ADMIN.update("""
                insert into hr.person_contact (tenant_id, id, person_id, contact_type, contact_value, is_primary)
                values (?, ?, ?, 'PERSONAL_EMAIL', 'leaver@personal.example', true)""", tenant, Ids.newId(), person);
        ADMIN.update("update core.user_account set status = 'FORMER_EMPLOYEE', person_id = ? where id = ?", person,
                worker1.userId());
        kc.sessions = 1;
        userStatusEvent(worker1, "FORMER_EMPLOYEE");
        deliver();
        assertThat(kc.loginMode).isEqualTo(LoginMode.EMAIL_OTP);
        assertThat(kc.email).isEqualTo("leaver@personal.example");
        assertThat(kc.hasPassword).isFalse();
        assertThat(kc.sessions).isZero();
        assertThat(ADMIN.queryForObject("select count(*) from saas.identity_action where tenant_id = ? "
                + "and detail::text like '%personal.example%'", Integer.class, tenant)).isZero();   // never stored

        // rehire: back to password login
        ADMIN.update("update core.user_account set status = 'ACTIVE' where id = ?", worker1.userId());
        userStatusEvent(worker1, "ACTIVE");
        deliver();
        assertThat(kc.loginMode).isEqualTo(LoginMode.PASSWORD);
        assertThat(actions(worker1.userId())).contains("LOGIN_SWITCHED_TO_EMAIL_OTP", "LOGIN_RESTORED_PASSWORD");

        // former employee without personal e-mail: no login at all, HR provides the documents
        TestUser worker2 = FIX.user(tenant, "w2-" + sfx());
        InMemoryIdentityProvider.User kc2 = idp.member(tenant, worker2.identityId());
        ADMIN.update("update core.user_account set status = 'FORMER_EMPLOYEE' where id = ?", worker2.userId());
        userStatusEvent(worker2, "FORMER_EMPLOYEE");
        deliver();
        assertThat(kc2.enabled).isFalse();
        assertThat(kc2.loginMode).isEqualTo(LoginMode.PASSWORD);
        assertThat(actions(worker2.userId())).containsExactly("LEAVER_NO_EMAIL");
        assertThat(ADMIN.queryForObject("""
                select status from saas.inbox_message where consumer = 'saas.IdentitySync' and tenant_id = ?
                 order by received_at desc limit 1""", String.class, tenant)).isEqualTo("PROCESSED");
    }

    @Test
    void forcedLogoutOfAUserTheTenantAndMyself() throws Exception {
        TestUser u = FIX.user(tenant, "s-" + sfx());
        idp.member(tenant, u.identityId()).sessions = 3;
        idp.user(admin.identityId()).sessions = 1;

        mvc.perform(post("/api/v1/saas/identity/users/" + u.userId() + "/logout").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionsEnded").value(3));
        assertThat(idp.user(u.identityId()).sessions).isZero();

        idp.user(u.identityId()).sessions = 1;
        mvc.perform(post("/api/v1/saas/identity/sessions/logout-all").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.usersLoggedOut").value(2));
        assertThat(idp.user(u.identityId()).sessions).isZero();

        idp.user(u.identityId()).sessions = 2;
        mvc.perform(post("/api/v1/saas/identity/me/logout-everywhere").with(as(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessionsEnded").value(2));
        // a plain user may not force others out
        mvc.perform(post("/api/v1/saas/identity/users/" + admin.userId() + "/logout").with(as(u)))
                .andExpect(status().isForbidden());
        assertThat(ADMIN.queryForList("select action from saas.identity_action where tenant_id = ? order by occurred_at, id",
                String.class, tenant))
                .containsExactly("FORCE_LOGOUT_USER", "FORCE_LOGOUT_TENANT", "LOGOUT_EVERYWHERE");
    }

    @Test
    void myAccountShowsMySessionsAndEndsOneOfThem() throws Exception {
        TestUser u = FIX.user(tenant, "me-" + sfx());
        idp.member(tenant, u.identityId()).sessions = 2;

        mvc.perform(get("/api/v1/saas/identity/me").with(as(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.loginMode").value("PASSWORD"))
                .andExpect(jsonPath("$.sessions.length()").value(2));
        mvc.perform(delete("/api/v1/saas/identity/me/sessions/" + u.identityId() + "-s2").with(as(u)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sessions.length()").value(1));
        // a session of someone else is not mine
        mvc.perform(delete("/api/v1/saas/identity/me/sessions/" + admin.identityId() + "-s1").with(as(u)))
                .andExpect(status().isNotFound());
        assertThat(idp.user(u.identityId()).sessions).isEqualTo(1);
    }

    @Test
    void bulkEssActivationNeverIssuesAnythingWithoutEmail() throws Exception {
        String s = sfx();
        UUID withEmail = essUser("nv01-" + s, "nv01-" + s + "@work.example", "ACTIVE");
        UUID noEmail = essUser("nv02-" + s, null, "ACTIVE");
        UUID gone = essUser("nv03-" + s, "nv03-" + s + "@work.example", "DEACTIVATED");

        mvc.perform(post("/api/v1/saas/identity/ess-activations").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"userAccountIds\":[\"%s\",\"%s\",\"%s\",\"%s\"]}"
                                .formatted(withEmail, noEmail, gone, Ids.newId())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.SENT").value(1))
                .andExpect(jsonPath("$.counts.SKIPPED_NO_EMAIL").value(1))
                .andExpect(jsonPath("$.counts.SKIPPED_STATUS").value(1))
                .andExpect(jsonPath("$.counts.NOT_FOUND").value(1));

        UUID identity = ADMIN.queryForObject("select identity_id from core.user_account where id = ?", UUID.class,
                withEmail);
        assertThat(identity).isNotNull();
        assertThat(idp.user(identity).username).isEqualTo(slug() + ".nv01-" + s);
        assertThat(idp.activationMails(identity)).singleElement().satisfies(m -> {
            assertThat(m.email()).isEqualTo("nv01-" + s + "@work.example");
            assertThat(m.lifespan()).isEqualTo(Duration.ofHours(72));
        });
        // R3-05: no identity, no activation, no code for the employee without e-mail
        assertThat(ADMIN.queryForObject("select identity_id from core.user_account where id = ?", UUID.class, noEmail))
                .isNull();
        assertThat(ADMIN.queryForMap("select status, identity_id, sent_count, expires_at from saas.ess_activation "
                + "where tenant_id = ? and user_account_id = ?", tenant, noEmail))
                .containsEntry("status", "SKIPPED_NO_EMAIL").containsEntry("sent_count", 0)
                .containsEntry("identity_id", null).containsEntry("expires_at", null);
        assertThat(idp.activationMailsTo("nv03-" + s + "@work.example")).isEmpty();
        mvc.perform(get("/api/v1/saas/identity/ess-activations/without-email").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$[*].userAccountId").value(org.hamcrest.Matchers.contains(noEmail.toString())));

        // resend: a new link, counted; once activated a resend is refused
        mvc.perform(post("/api/v1/saas/identity/ess-activations/" + withEmail + "/resend").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("SENT"))
                .andExpect(jsonPath("$.sentCount").value(2));
        assertThat(idp.activationMails(identity)).hasSize(2);
        mvc.perform(post("/api/v1/saas/identity/ess-activations/" + noEmail + "/resend").with(as(admin)))
                .andExpect(status().isConflict());
        idp.user(identity).hasPassword = true;
        mvc.perform(post("/api/v1/saas/identity/ess-activations/" + withEmail + "/resend").with(as(admin)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("already-active"));
        assertThat(ADMIN.queryForObject("select status from saas.ess_activation where tenant_id = ? "
                + "and user_account_id = ?", String.class, tenant, withEmail)).isEqualTo("ACTIVATED");
    }

    @Test
    void securityReportCountsEventsAndMfaAdoptionAndExportsCsv() throws Exception {
        Instant now = Instant.now();
        UUID a = admin.identityId();
        idp.record(tenant, new SecurityEvent(now.minusSeconds(600), "LOGIN", a, null, "10.0.0.1"));
        idp.record(tenant, new SecurityEvent(now.minusSeconds(500), "LOGIN", a, null, "10.0.0.1"));
        idp.record(tenant, new SecurityEvent(now.minusSeconds(400), "LOGIN_ERROR", a, "invalid_user_credentials",
                "10.0.0.9"));
        idp.record(tenant, new SecurityEvent(now.minusSeconds(300), "LOCKOUT", a, "user_temporarily_disabled",
                "10.0.0.9"));
        idp.record(FIX.tenant("idn-other"), new SecurityEvent(now.minusSeconds(300), "LOGIN", a, null, null));
        idp.user(a).mfaEnrolled = true;

        mvc.perform(get("/api/v1/saas/identity/security-report").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts.LOGIN").value(2))
                .andExpect(jsonPath("$.counts.LOGIN_ERROR").value(1))
                .andExpect(jsonPath("$.counts.LOCKOUT").value(1))
                .andExpect(jsonPath("$.lockedUsers").value(1))
                .andExpect(jsonPath("$.mfaRequired").value(1))
                .andExpect(jsonPath("$.mfaEnrolled").value(1))
                .andExpect(jsonPath("$.mfaMissing").value(0))
                .andExpect(jsonPath("$.events[0].type").value("LOCKOUT"))
                .andExpect(jsonPath("$.events[0].login").value(admin.login()));
        mvc.perform(get("/api/v1/saas/identity/security-report.csv").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(content().string(containsString("at,source,type,user_account_id,login,detail,ip_address")))
                .andExpect(content().string(containsString("\"LOGIN_ERROR\"")));
        mvc.perform(get("/api/v1/saas/identity/security-report").with(as(admin))
                        .param("from", now.minus(Duration.ofDays(200)).toString()))
                .andExpect(status().isUnprocessableContent());
    }

    // ---------------------------------------------------------------- helpers

    private void deliver() {
        relay.drain(500);
        worker.drain(50);
    }

    private void userStatusEvent(TestUser user, String status) {
        EventBusIT.outbox("core", tenant, "core.UserStatusChanged", """
                {"tenantId":"%s","userAccountId":"%s","status":"%s","identityId":"%s"}"""
                .formatted(tenant, user.userId(), status, user.identityId()));
    }

    private List<String> actions(UUID user) {
        return ADMIN.queryForList("select action from saas.identity_action where tenant_id = ? "
                + "and target_user_account_id = ? order by occurred_at, id", String.class, tenant, user);
    }

    private UUID essUser(String login, String email, String status) {
        UUID id = Ids.newId();
        ADMIN.update("""
                insert into core.user_account (tenant_id, id, login, email, status, employment_id)
                values (?, ?, ?, ?, ?, ?)""", tenant, id, login, email, status, Ids.newId());
        return id;
    }

    private String slug() {
        return ADMIN.queryForObject("select slug from saas.tenant where id = ?", String.class, tenant);
    }

    private static String sfx() {
        return Ids.newId().toString().substring(28);
    }

    private static RequestPostProcessor stepUp(TestUser user) {
        return SecurityMockMvcRequestPostProcessors.jwt().jwt(j -> j.subject(user.identityId().toString())
                .claim("tenant_id", user.tenantId().toString()).claim("acr", "2")
                .claim("auth_time", Instant.now().getEpochSecond()));
    }

    private static String policy(int minLength, int idleMinutes, int maxHours) {
        return """
                {"passwordMinLength":%d,"passwordMinUpper":1,"passwordMinLower":1,"passwordMinDigits":1,
                 "passwordMinSpecial":0,"passwordHistory":5,"passwordMaxAgeDays":null,"passwordBreachedCheck":true,
                 "lockoutMaxFailures":5,"lockoutMinutes":15,"mfaExtraRoleCodes":[],"mfaEssRequired":false,
                 "mfaEmailOtpAllowed":true,"sessionIdleMinutes":%d,"sessionMaxHours":%d,"sessionMaxConcurrent":null,
                 "activationLinkHours":72,"activationMaxResends":3}""".formatted(minLength, idleMinutes, maxHours)
                .replace("\n", "");
    }
}
