package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.jwt;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.request.RequestPostProcessor;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-SAAS-052 through the REST API: the output file centre lists Payroll's bank payment file and GL journal of an
 * approved run (only within the caller's legal-entity scope), the bank file needs a step-up authenticated session,
 * every download is recorded with the checksum of the bytes and audited, and marking the bank file uploaded makes it
 * SENT in Payroll and keeps the date in the centre's history.
 */
class OutputFileCentreIT extends PayoutTestBase {

    static final String CENTRE = "/api/v1/saas/output-files";

    static RequestPostProcessor stepUp(TestUser user) {
        return jwt().jwt(j -> j.subject(user.identityId().toString()).claim("tenant_id", user.tenantId().toString())
                .jti("jti-centre").claim("acr", "mfa").claim("auth_time", Instant.now().getEpochSecond()));
    }

    void grantCentre(World w, TestUser user, String scope, List<UUID> ids) {
        UUID role = FIX.role(w.tenant(), "CENTRE_" + UUID.randomUUID().toString().substring(0, 6), false,
                SaasPermissions.OUTPUT_FILE_VIEW, SaasPermissions.OUTPUT_FILE_UPDATE);
        FIX.assign(user, role, scope, ids, true, TestFixtures.EPOCH, null);
    }

    @Test
    void bankAndGlFilesAreListedDownloadedWithStepUpAndMarkedUploaded() throws Exception {
        World w = world("pay-centre");
        grantCentre(w, w.pay(), "TENANT", List.of());
        grantCentre(w, w.otherLe(), "TENANT", List.of());
        String both = template(w, "OUT-C", "BOTH");
        String gen = postJson(w.pay(), "/api/v1/payroll/runs/" + w.run() + "/bank-files",
                "{\"templateId\":\"%s\"}".formatted(both)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        UUID bankFile = UUID.fromString(JsonPath.read(gen, "$.files[0].id"));
        for (String[] m : new String[][] {{"BASE_SALARY", "642", "334"}, {"SI_EE", "334", "3383"},
            {"PIT", "334", "3335"}, {"SI_ER", "642", "3383"}, {"TU_ER", "642", "3382"}, {"NET_PAY", "334", "112"}}) {
            postJson(w.pay(), "/api/v1/payroll/gl-mappings", """
                    {"legalEntityId":"%s","componentCode":"%s","debitAccount":"%s","creditAccount":"%s",
                     "validFrom":"2027-01-01"}""".formatted(w.le(), m[0], m[1], m[2])).andExpect(status().isCreated());
        }
        String gl = postJson(w.pay(), "/api/v1/payroll/runs/" + w.run() + "/gl-journals", "{}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID journal = UUID.fromString(JsonPath.read(gl, "$.journal.id"));

        mvc.perform(get(CENTRE + "/kinds").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.code == 'BANK_PAYMENT_FILE')].stepUp").value(true))
                .andExpect(jsonPath("$[?(@.code == 'GL_JOURNAL')].uploadTarget").value("ACCOUNTING"))
                // no pay.pit.declaration: the tax kinds are not offered at all
                .andExpect(jsonPath("$[?(@.code == 'PIT_05KK_XML')]").isEmpty());
        mvc.perform(get(CENTRE).with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2))
                .andExpect(jsonPath("$[?(@.kind.code == 'BANK_PAYMENT_FILE')].file.id").value(bankFile.toString()))
                .andExpect(jsonPath("$[?(@.kind.code == 'GL_JOURNAL')].file.id").value(journal.toString()));
        // another legal entity's user sees none of them, and cannot download them
        mvc.perform(get(CENTRE).with(as(w.otherLe()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(0));
        mvc.perform(get(CENTRE + "/GL_JOURNAL/" + journal + "/content").with(as(w.otherLe())))
                .andExpect(status().isNotFound());

        // bank file: step-up required
        mvc.perform(get(CENTRE + "/BANK_PAYMENT_FILE/" + bankFile + "/content").with(as(w.pay())))
                .andExpect(status().isForbidden()).andExpect(jsonPath("$.code").value("step-up-required"));
        String sha = mvc.perform(get(CENTRE + "/BANK_PAYMENT_FILE/" + bankFile + "/content").with(stepUp(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getHeader("X-Content-SHA256");
        assertThat(sha).hasSize(64);
        String csv = mvc.perform(get(CENTRE + "/GL_JOURNAL/" + journal + "/content").with(as(w.pay())))
                .andExpect(status().isOk()).andExpect(header().exists("X-Content-SHA256"))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(csv).contains("journal_no");

        // uploaded to the bank: Payroll marks the file SENT, the centre keeps the date and reference
        mvc.perform(post(CENTRE + "/BANK_PAYMENT_FILE/" + bankFile + "/uploaded").with(as(w.pay()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"uploadedOn\":\"%s\",\"reference\":\"IB-2027-001\"}".formatted(LocalDate.now())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.file.status").value("SENT"))
                .andExpect(jsonPath("$.uploadReference").value("IB-2027-001"))
                .andExpect(jsonPath("$.downloads").value(1))
                .andExpect(jsonPath("$.history[0].stepUp").value(true))
                .andExpect(jsonPath("$.history[1].action").value("UPLOADED"));
        mvc.perform(post(CENTRE + "/BANK_PAYMENT_FILE/" + bankFile + "/uploaded").with(as(w.pay()))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"uploadedOn\":\"2999-01-01\"}"))
                .andExpect(status().isUnprocessableContent());
        assertThat(ADMIN.queryForObject("select status from pay.bank_payment_file where id = ?", String.class,
                bankFile)).isEqualTo("SENT");

        assertThat(ADMIN.queryForList("""
                select file_kind || ':' || action || ':' || coalesce(content_sha256, '-') from saas.output_file_event
                 where tenant_id = ? order by occurred_at, id""", String.class, w.tenant()))
                .containsExactly("BANK_PAYMENT_FILE:DOWNLOADED:" + sha, "GL_JOURNAL:DOWNLOADED:"
                        + ADMIN.queryForObject("select content_sha256 from saas.output_file_event where file_id = ?",
                        String.class, journal), "BANK_PAYMENT_FILE:UPLOADED:-");
        assertThat(ADMIN.queryForList("""
                select action from audit.audit_event where tenant_id = ? and change ->> 'via' = 'saas.reporting'
                 order by occurred_at, id""", String.class, w.tenant()))
                .containsExactly("PERSONAL_DATA_DOWNLOADED", "DOWNLOAD", "MARK_UPLOADED");
    }
}
