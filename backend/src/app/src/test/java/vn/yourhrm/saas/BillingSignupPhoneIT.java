package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.context.TestPropertySource;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.saas.internal.infra.billing.DevSignupTextMessages;

/**
 * D-dev1-15: with {@code yhrm.saas.signup.phone-otp=true} a sign-up with a phone number confirms a phone code (sent
 * through the text message port) after the e-mail code; a rejected sign-up loses its phone number.
 */
@TestPropertySource(properties = "yhrm.saas.signup.phone-otp=true")
class BillingSignupPhoneIT extends BillingTestBase {

    static final String CODE = "135790";

    @Autowired
    DevSignupTextMessages texts;

    ResultActions pub(String path, String json, String ip) throws Exception {
        return mvc.perform(post(path).with(r -> {
            r.setRemoteAddr(ip);
            return r;
        }).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    void knownCode(String id) throws Exception {
        ADMIN.update("update saas.signup_request set otp_hash = ? where id = ?::uuid",
                BillingTrialIT.sha256(id + ":" + CODE), id);
    }

    @Test
    void thePhoneCodeFollowsTheEmailCodeAndARejectedSignupForgetsThePhone() throws Exception {
        String sfx = sfx();
        UUID pv = planVersion(sfx);
        String campaign = ("PH-" + sfx).toUpperCase();
        opPut("/api/v1/platform/billing/trial-campaigns", """
                {"code":"%s","name":"Thử ĐT","planVersionId":"%s","trialDays":14}""".formatted(campaign, pv))
                .andExpect(status().isOk());
        String ip = BillingTrialIT.ip();
        String tax = BillingTrialIT.taxCode();
        String id = read(pub("/api/v1/public/signup", """
                {"email":"dt@thu-%s.vn","fullName":"Phạm D","companyName":"Công ty ĐT %s","taxCode":"%s",
                 "campaign":"%s","phone":"0912345678"}""".formatted(sfx, sfx, tax, campaign), ip)
                .andExpect(status().isCreated()), "$.signupId");
        knownCode(id);
        pub("/api/v1/public/signup/" + id + "/verify", "{\"code\":\"" + CODE + "\"}", ip).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PENDING_PHONE_OTP"));
        assertThat(texts.sent()).anySatisfy(m -> assertThat(m.phone()).isEqualTo("0912345678"));
        knownCode(id);
        pub("/api/v1/public/signup/" + id + "/verify", "{\"code\":\"" + CODE + "\"}", ip).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("PROVISIONED"));
        assertThat(ADMIN.queryForObject("select phone_verified from saas.signup_request where id = ?::uuid",
                Boolean.class, id)).isTrue();

        // the same MST again: review, then rejected, and the phone number is dropped
        String second = read(pub("/api/v1/public/signup", """
                {"email":"dt2@khac-%s.vn","fullName":"Phạm E","companyName":"Công ty ĐT2 %s","taxCode":"%s",
                 "campaign":"%s","phone":"0987654321"}""".formatted(sfx, sfx, tax, campaign), BillingTrialIT.ip())
                .andExpect(status().isCreated()), "$.signupId");
        opPost("/api/v1/platform/billing/signups/" + second + "/reject", "{\"reason\":\"Trùng MST\"}")
                .andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select phone is null from saas.signup_request where id = ?::uuid",
                Boolean.class, second)).isTrue();
    }
}
