package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.header;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-099 through the REST API as {@code yhrm_app_pay}: a tenant template, a new version, the sample preview,
 * an invalid layout, a platform (global) template visible but read-only, and the tenant-wide update permission.
 */
class BankFileTemplateIT extends IntegrationTest {

    static final String BASE = "/api/v1/payroll/bank-file-templates";

    static final String CSV = """
            {"code":"vcb-salary","bankCode":"vcb","name":"VCB lương","fileFormat":"CSV","encoding":"UTF-8",
             "layout":{"diacritics":false,"detail":[{"name":"STT","source":"LINE_NO"},
               {"name":"So TK","source":"ACCOUNT_NO"},{"name":"Ten","source":"PAYEE_NAME"},
               {"name":"So tien","source":"AMOUNT"}]}}""";

    ResultActions send(TestUser u, org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder b,
            String json) throws Exception {
        return mvc.perform(b.with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    @Test
    void templatesAreVersionedPreviewedAndGlobalOnesAreReadOnly() throws Exception {
        UUID tenant = FIX.tenant("pay-bank-template");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID role = FIX.role(tenant, "PAY_BANK", false, PayrollPermissions.BANKFILE_VIEW,
                PayrollPermissions.BANKFILE_UPDATE);
        TestUser admin = FIX.user(tenant, "bank-admin-" + suffix + "@test.local");
        TestUser leAdmin = FIX.user(tenant, "bank-le-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(leAdmin, role, "LEGAL_ENTITY", List.of(le), true, TestFixtures.EPOCH, null);

        // tenant-wide configuration
        send(leAdmin, post(BASE), CSV).andExpect(status().isForbidden());
        String created = send(admin, post(BASE), CSV).andExpect(status().isCreated())
                .andExpect(jsonPath("$.code").value("VCB-SALARY")).andExpect(jsonPath("$.bankCode").value("VCB"))
                .andExpect(jsonPath("$.templateVersion").value(1)).andExpect(jsonPath("$.global").value(false))
                .andReturn().getResponse().getContentAsString();
        UUID v1 = UUID.fromString(JsonPath.read(created, "$.id"));
        send(admin, post(BASE), CSV).andExpect(status().isConflict());

        String sample = mvc.perform(post(BASE + "/" + v1 + "/preview").with(as(leAdmin)))
                .andExpect(status().isOk())
                .andExpect(header().string("Content-Disposition", "attachment; filename=\"VCB-SALARY-v1-sample.csv\""))
                .andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        assertThat(sample).isEqualTo("STT,So TK,Ten,So tien\r\n1,1903456789012,Nguyen Thi Anh Tuyet,18450000\r\n"
                + "2,0071000123456,Dang Van Duc,9720500\r\n");

        // a new version changes the format; v1 stays as it was
        String v2 = send(admin, post(BASE + "/" + v1 + "/versions"), """
                {"fileFormat":"FIXED_WIDTH","encoding":"US-ASCII","layout":{"diacritics":false,"detail":[
                  {"name":"Acc","source":"ACCOUNT_NO","width":14},{"name":"Amt","source":"AMOUNT","width":12}]}}""")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.templateVersion").value(2))
                .andExpect(jsonPath("$.name").value("VCB lương")).andReturn().getResponse().getContentAsString();
        send(admin, post(BASE + "/" + v1 + "/versions"), """
                {"fileFormat":"FIXED_WIDTH","layout":{"detail":[{"name":"Acc","source":"ACCOUNT_NO","width":5}]}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("bank-file-field-overflow"));
        send(admin, put(BASE + "/" + v1 + "/status"), "{\"status\":\"INACTIVE\",\"version\":0}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("INACTIVE"));
        mvc.perform(get(BASE).param("bankCode", "vcb").param("status", "ACTIVE").with(as(leAdmin)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(JsonPath.<String>read(v2, "$.id")));

        // a platform template: visible, not changeable, copied into a tenant version
        UUID global = ADMIN.queryForObject("""
                insert into pay.bank_file_template (tenant_id, code, bank_code, name, file_format, layout)
                values (sys.global_tenant_id(), ?, 'BIDV', 'BIDV chuẩn', 'CSV',
                        '{"detail":[{"name":"TK","source":"ACCOUNT_NO"}]}') returning id""", UUID.class,
                "BIDV-STD-" + suffix);
        mvc.perform(get(BASE + "/" + global).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.global").value(true));
        send(admin, put(BASE + "/" + global + "/status"), "{\"status\":\"INACTIVE\",\"version\":0}")
                .andExpect(status().isConflict());
        send(admin, post(BASE + "/" + global + "/versions"), "{}").andExpect(status().isCreated())
                .andExpect(jsonPath("$.templateVersion").value(2)).andExpect(jsonPath("$.global").value(false));
        ADMIN.update("delete from pay.bank_file_template where id = ?", global);
    }
}
