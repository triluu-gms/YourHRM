package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-101 through the REST API as {@code yhrm_app_pay}: tenant-wide and legal-entity mappings of kernel codes
 * (engine-owned component created on first mapping), scope, overlap, unmapped components and the journal preview.
 */
class GlMappingIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/gl-mappings";

    ResultActions send(TestUser u, MockHttpServletRequestBuilder b, String json) throws Exception {
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void mappingsPerLegalEntityAndJournalPreview() throws Exception {
        UUID tenant = FIX.tenant("pay-gl-mapping");
        String suffix = tenant.toString().substring(24);
        UUID le1 = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_GL", false, PayrollPermissions.GL_VIEW, PayrollPermissions.GL_UPDATE);
        TestUser admin = FIX.user(tenant, "gl-admin-" + suffix + "@test.local");
        TestUser leAdmin = FIX.user(tenant, "gl-le-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(leAdmin, role, "LEGAL_ENTITY", List.of(le1), true, TestFixtures.EPOCH, null);

        String tenantWide = """
                {"componentCode":"base_salary","debitAccount":"642","creditAccount":"334","validFrom":"2027-01-01"}""";
        send(leAdmin, post(BASE), tenantWide).andExpect(status().isForbidden());
        send(admin, post(BASE), tenantWide).andExpect(status().isCreated())
                .andExpect(jsonPath("$.componentCode").value("BASE_SALARY"))
                .andExpect(jsonPath("$.costCategory").value("ANY"))
                .andExpect(jsonPath("$.chartOfAccounts").value("TT99")); // PAY-P2-30: TT99 by default
        assertThat(ADMIN.queryForObject("""
                select is_system from pay.salary_component where tenant_id = ? and code = 'BASE_SALARY'""",
                Boolean.class, tenant)).isTrue();

        String direct = send(leAdmin, post(BASE), """
                {"legalEntityId":"%s","componentCode":"BASE_SALARY","costCategory":"DIRECT","debitAccount":"622",
                 "creditAccount":"334","validFrom":"2027-01-01"}""".formatted(le1))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID directId = UUID.fromString(JsonPath.read(direct, "$.id"));
        send(leAdmin, post(BASE), """
                {"legalEntityId":"%s","componentCode":"BASE_SALARY","debitAccount":"622","creditAccount":"334",
                 "validFrom":"2027-01-01"}""".formatted(le2)).andExpect(status().isNotFound());
        send(admin, post(BASE), """
                {"legalEntityId":"%s","componentCode":"BASE_SALARY","costCategory":"DIRECT","debitAccount":"627",
                 "creditAccount":"334","validFrom":"2027-06-01"}""".formatted(le1))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("gl-mapping-overlap"));
        send(admin, post(BASE), """
                {"componentCode":"NO_SUCH","debitAccount":"622","creditAccount":"334","validFrom":"2027-01-01"}""")
                .andExpect(status().isUnprocessableContent());
        send(admin, post(BASE), """
                {"componentCode":"PIT","debitAccount":"334","creditAccount":"334","validFrom":"2027-01-01"}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-gl-mapping"));

        // le1 sees its own and the tenant-wide mapping
        mvc.perform(get(BASE).param("legalEntityId", le1.toString()).with(as(leAdmin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(2));
        mvc.perform(get(BASE + "/unmapped").param("legalEntityId", le1.toString()).param("asOf", "2027-01-31")
                .with(as(leAdmin))).andExpect(status().isOk())
                .andExpect(jsonPath("$[?(@.componentCode == 'BASE_SALARY')]").isEmpty())
                .andExpect(jsonPath("$[?(@.componentCode == 'SI_EE')].system").value(true));

        send(leAdmin, post(BASE + "/preview-journal"), """
                {"legalEntityId":"%s","postingDate":"2027-01-31","lines":[
                  {"componentCode":"BASE_SALARY","kind":"EARNING","amount":20000000,"costCategory":"DIRECT"},
                  {"componentCode":"BASE_SALARY","kind":"EARNING","amount":8000000,"costCategory":"ADMIN"},
                  {"componentCode":"SI_EE","kind":"EMPLOYEE_CONTRIBUTION","amount":2240000}]}""".formatted(le1))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.totalDebit").value(28000000))
                .andExpect(jsonPath("$.totalCredit").value(28000000))
                .andExpect(jsonPath("$.lines[0].accountCode").value("622"))
                .andExpect(jsonPath("$.lines[1].accountCode").value("642"))
                .andExpect(jsonPath("$.unmapped[0].componentCode").value("SI_EE"));

        // end-dating the legal entity's mapping
        send(leAdmin, put(BASE + "/" + directId), """
                {"costCategory":"DIRECT","debitAccount":"622","creditAccount":"334","validFrom":"2027-01-01",
                 "validTo":"2027-07-01","version":0}""").andExpect(status().isOk())
                .andExpect(jsonPath("$.validTo").value("2027-07-01")).andExpect(jsonPath("$.version").value(1));
        send(leAdmin, put(BASE + "/" + directId), """
                {"costCategory":"DIRECT","debitAccount":"622","creditAccount":"334","validFrom":"2027-01-01",
                 "version":0}""").andExpect(status().isConflict());
    }
}
