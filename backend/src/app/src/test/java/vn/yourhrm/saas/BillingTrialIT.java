package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.nio.charset.StandardCharsets;
import java.security.MessageDigest;
import java.time.LocalDate;
import java.util.HexFormat;
import java.util.UUID;
import java.util.concurrent.ThreadLocalRandom;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.internal.domain.billing.SignupRules;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.support.RecordingTrialSampleData;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-SAAS-004/005: a prospect signs up anonymously (MST check, e-mail code), the trial tenant is provisioned on the
 * campaign's edition with its employee limit; reminders before the end, read-only after it, offboarding after the
 * purge delay unless converted; an expired trial converts to a paid plan and is reactivated. A sign-up that looks
 * like a duplicate (MST already a customer or already trialled) waits for an operator's decision.
 */
class BillingTrialIT extends BillingTestBase {

    static final String BIL = "/api/v1/platform/billing";
    static final String CODE = "424242";

    @Autowired
    RecordingTrialSampleData sampleData;

    static String taxCode() {
        while (true) {
            StringBuilder nine = new StringBuilder("0");
            for (int i = 0; i < 8; i++) {
                nine.append(ThreadLocalRandom.current().nextInt(10));
            }
            int d = SignupRules.checkDigit(nine.toString());
            if (d >= 0) {
                return nine.toString() + d;
            }
        }
    }

    static String ip() {
        ThreadLocalRandom r = ThreadLocalRandom.current();
        return "10." + r.nextInt(256) + "." + r.nextInt(256) + "." + (1 + r.nextInt(250));
    }

    static String sha256(String s) throws Exception {
        return HexFormat.of().formatHex(MessageDigest.getInstance("SHA-256").digest(s.getBytes(StandardCharsets.UTF_8)));
    }

    ResultActions pub(String path, String json, String ip) throws Exception {
        return mvc.perform(post(path).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content(json == null ? "{}" : json));
    }

    String campaign(String sfx, UUID pv) throws Exception {
        String code = ("IT-" + sfx).toUpperCase();
        opPut(BIL + "/trial-campaigns", """
                {"code":"%s","name":"Dùng thử IT","planVersionId":"%s","trialDays":14,"employeeLimit":25,
                 "purgeAfterDays":30}""".formatted(code, pv)).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value(code)).andExpect(jsonPath("$.trialDays").value(14));
        return code;
    }

    /** Starts a sign-up and sets a known code (the real one only goes out by e-mail). */
    String signup(String sfx, String email, String tax, String campaign, String ip) throws Exception {
        String id = read(pub("/api/v1/public/signup", """
                {"email":"%s","fullName":"Trần Thị B","companyName":"Công ty TNHH Thử %s","taxCode":"%s",
                 "campaign":"%s","phone":"0901 234 567"}""".formatted(email, sfx, tax, campaign), ip)
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("PENDING_OTP")), "$.signupId");
        ADMIN.update("update saas.signup_request set otp_hash = ? where id = ?::uuid", sha256(id + ":" + CODE), id);
        return id;
    }

    @Test
    void aTrialIsProvisionedRemindedExpiredAndConverted() throws Exception {
        String sfx = sfx();
        UUID pv = planVersion(sfx);
        String campaign = campaign(sfx, pv);
        String ip = ip();
        String email = "hr@thu-" + sfx + ".vn";

        pub("/api/v1/public/signup", """
                {"email":"%s","fullName":"B","companyName":"X","taxCode":"0100100078","campaign":"%s"}"""
                .formatted(email, campaign), ip).andExpect(status().isUnprocessableEntity())
                .andExpect(jsonPath("$.code").value("invalid-tax-code"));
        String id = signup(sfx, email, taxCode(), campaign, ip);
        pub("/api/v1/public/signup/" + id + "/verify", "{\"code\":\"000000\"}", ip)
                .andExpect(status().isUnprocessableEntity());
        String slug = read(pub("/api/v1/public/signup/" + id + "/verify",
                "{\"code\":\"" + CODE + "\",\"address\":\"Q3, HCM\"}", ip).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROVISIONED")), "$.tenantSlug");
        assertThat(slug).startsWith("thu-" + sfx);
        // anonymous self-service: audited under the reserved actor with the request id (D-dev1-11)
        assertThat(count("""
                select count(*) from saas.platform_audit_event where action in ('SIGNUP_STARTED', 'TRIAL_SIGNUP_PROVISIONED')
                   and actor_id = '00000000-0000-7000-8000-000000005e1f' and detail ->> 'signupId' = ?
                   and detail -> 'selfService' ->> 'requestId' is not null""", id)).isEqualTo(2);
        pub("/api/v1/public/signup/" + id + "/verify", "{\"code\":\"" + CODE + "\"}", ip)
                .andExpect(status().isConflict());

        UUID tenant = ADMIN.queryForObject("select tenant_id from saas.signup_request where id = ?::uuid", UUID.class,
                id);
        LocalDate today = today();
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("TRIAL");
        assertThat(ADMIN.queryForObject("select trial_ends_on from saas.trial_tenant where tenant_id = ?",
                LocalDate.class, tenant)).isEqualTo(today.plusDays(13));
        assertThat(count("""
                select count(*) from saas.entitlement where tenant_id = ? and feature_key = 'limit.employees'
                   and source = 'TRIAL' and limit_value = 25""", tenant)).isEqualTo(1);
        TestUser owner = owner(tenant);
        asGet(owner, "/api/v1/saas/billing/trial").andExpect(status().isOk())
                .andExpect(jsonPath("$.trialEndsOn").value(today.plusDays(13).toString()));

        // seven days left: one reminder, never twice
        opPost(BIL + "/trial-runs", "{\"day\":\"" + today.plusDays(6) + "\"}").andExpect(status().isOk());
        opPost(BIL + "/trial-runs", "{\"day\":\"" + today.plusDays(6) + "\"}").andExpect(status().isOk());
        assertThat(count("select count(*) from saas.billing_notice where tenant_id = ? and kind = 'TRIAL_ENDING_7'",
                tenant)).isEqualTo(1);

        // the day after the last trial day: read-only, purge date set
        opPost(BIL + "/trial-runs", "{\"day\":\"" + today.plusDays(14) + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state || '/' || suspension_mode from saas.tenant where id = ?",
                String.class, tenant)).isEqualTo("SUSPENDED/READ_ONLY");
        assertThat(ADMIN.queryForObject("select purge_on from saas.trial_tenant where tenant_id = ?", LocalDate.class,
                tenant)).isEqualTo(today.plusDays(44));
        asGet(owner, "/api/v1/saas/billing/trial").andExpect(status().isOk())
                .andExpect(jsonPath("$.purgeOn").value(today.plusDays(44).toString()));

        // the owner converts the read-only trial: active again, never offboarded
        priceBook(sfx, tenant);
        UUID pro = otherPlanVersion("PRO-" + sfx, "[\"core\",\"hr\",\"att\"]");
        asPost(owner, "/api/v1/saas/billing/plan-change/preview", "{\"planVersionId\":\"" + pro + "\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.mode").value("TRIAL_CONVERSION"));
        asPost(owner, "/api/v1/saas/billing/plan-change", "{\"planVersionId\":\"" + pro + "\"}")
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
        assertThat(count("select count(*) from saas.trial_tenant where tenant_id = ? and converted_at is not null",
                tenant)).isEqualTo(1);
        opPost(BIL + "/trial-runs", "{\"day\":\"" + today.plusDays(44) + "\"}").andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select state from saas.tenant where id = ?", String.class, tenant))
                .isEqualTo("ACTIVE");
    }

    @Test
    void aDuplicateWaitsForReviewAndWrongCodesLockTheSignup() throws Exception {
        String sfx = sfx();
        String campaign = campaign(sfx, planVersion(sfx));
        String tax = taxCode();
        String ip = ip();

        String first = signup(sfx, "a@thu-" + sfx + ".vn", tax, campaign, ip);
        pub("/api/v1/public/signup/" + first + "/verify", "{\"code\":\"" + CODE + "\"}", ip)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PROVISIONED"));

        // the same MST again (another e-mail): the visitor is told it is under review, never why
        String second = signup(sfx, "b@khac-" + sfx + ".vn", tax, campaign, ip());
        pub("/api/v1/public/signup/" + second + "/verify", "{\"code\":\"" + CODE + "\"}", ip)
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REVIEW"))
                .andExpect(jsonPath("$.duplicateReason").doesNotExist());
        opGet(BIL + "/signups?status=REVIEW").andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.id == '" + second + "')].duplicateReason").value("TAX_CODE_EXISTS"))
                .andExpect(jsonPath("$[0].otpHash").doesNotExist());
        opPost(BIL + "/signups/" + second + "/reject", "{}").andExpect(status().isUnprocessableEntity());
        opPost(BIL + "/signups/" + second + "/reject", "{\"reason\":\"Đã là khách hàng\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("REJECTED"));
        opPost(BIL + "/signups/" + second + "/approve", null).andExpect(status().isConflict());

        // five wrong codes end the sign-up
        String third = signup(sfx, "c@thu3-" + sfx + ".vn", taxCode(), campaign, ip());
        for (int i = 0; i < 4; i++) {
            pub("/api/v1/public/signup/" + third + "/verify", "{\"code\":\"111111\"}", ip)
                    .andExpect(status().isUnprocessableEntity());
        }
        pub("/api/v1/public/signup/" + third + "/verify", "{\"code\":\"111111\"}", ip)
                .andExpect(status().isTooManyRequests());
        pub("/api/v1/public/signup/" + third + "/verify", "{\"code\":\"" + CODE + "\"}", ip)
                .andExpect(status().isConflict());
        assertThat(ADMIN.queryForObject("select status from saas.signup_request where id = ?::uuid", String.class,
                third)).isEqualTo("EXPIRED");
    }

    /** D-dev1-16: sample data asked for at sign-up is loaded in the background and removed by the owner. */
    @Test
    void sampleDataIsLoadedInTheBackgroundAndRemovedByTheOwner() throws Exception {
        String sfx = sfx();
        String campaign = campaign(sfx, planVersion(sfx));
        String ip = ip();
        String id = read(pub("/api/v1/public/signup", """
                {"email":"mau@thu-%s.vn","fullName":"Lê C","companyName":"Công ty Mẫu %s","taxCode":"%s",
                 "campaign":"%s","sampleData":true}""".formatted(sfx, sfx, taxCode(), campaign), ip)
                .andExpect(status().isCreated()), "$.signupId");
        ADMIN.update("update saas.signup_request set otp_hash = ? where id = ?::uuid", sha256(id + ":" + CODE), id);
        pub("/api/v1/public/signup/" + id + "/verify", "{\"code\":\"" + CODE + "\"}", ip).andExpect(status().isOk());
        UUID tenant = ADMIN.queryForObject("select tenant_id from saas.signup_request where id = ?::uuid", UUID.class,
                id);
        String state = "NONE";
        for (int i = 0; i < 100 && !"LOADED".equals(state); i++) {
            Thread.sleep(100);
            state = ADMIN.queryForObject("select sample_status from saas.trial_tenant where tenant_id = ?",
                    String.class, tenant);
        }
        assertThat(state).isEqualTo("LOADED");
        assertThat(sampleData.calls(tenant)).singleElement()
                .satisfies(c -> assertThat(c.boundTenant()).isEqualTo(tenant));

        TestUser owner = owner(tenant);
        asGet(owner, "/api/v1/saas/billing/trial").andExpect(jsonPath("$.sampleStatus").value("LOADED"));
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/saas/billing/trial/sample-data").with(as(owner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.sampleStatus").value("REMOVED"));
        assertThat(sampleData.calls(tenant)).extracting(RecordingTrialSampleData.Call::op)
                .containsExactly("load", "remove");
        mvc.perform(org.springframework.test.web.servlet.request.MockMvcRequestBuilders
                        .delete("/api/v1/saas/billing/trial/sample-data").with(as(owner)))
                .andExpect(status().isConflict());
    }
}
