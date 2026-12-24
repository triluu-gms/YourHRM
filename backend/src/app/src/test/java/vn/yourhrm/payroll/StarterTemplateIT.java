package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;

/**
 * BR-PAY-011 (Phase 2): the Vietnamese starter template creates the components (presets + allowances, bonuses,
 * deductions), the DRAFT office / factory structures and the GL mappings of the legal entity (TT99 by default,
 * PAY-P2-05). Applying it again
 * creates nothing and lists everything as existing; each application is kept.
 */
class StarterTemplateIT extends PayP2Dev1TestBase {

    @Test
    void theTemplateIsAppliedOnceAndAgainIdempotently() throws Exception {
        World w = world("pay-starter-template", PayrollPermissions.TEMPLATE_APPLY, PayrollPermissions.GL_VIEW,
                PayrollPermissions.GL_UPDATE, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPENSATION_VIEW);
        mvc.perform(get("/api/v1/payroll/starter-template").with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.code").value("VN_STANDARD"))
                .andExpect(jsonPath("$.glMappings.TT133[?(@.componentCode == 'UI_ER')].creditAccount").value("3385"))
                .andExpect(jsonPath("$.glMappings.TT99[?(@.componentCode == 'UI_ER')].creditAccount").value("3386"))
                .andExpect(jsonPath("$.glMappings.TT200").exists());
        String first = body(send(w.admin(), post("/api/v1/payroll/starter-template/apply"), """
                {"validFrom":"2027-01-01","legalEntityId":"%s"}""".formatted(w.le()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.chartOfAccounts").value("TT99"))
                .andExpect(jsonPath("$.structures.created.length()").value(2)));
        assertThat(JsonPath.<List<String>>read(first, "$.components.created"))
                .contains("ALW_LUNCH", "ALW_RESPONSIBILITY", "BONUS_KPI", "DED_OTHER");
        assertThat(JsonPath.<List<String>>read(first, "$.glMappings.created"))
                .contains("BASE_SALARY/ANY", "BASE_SALARY/DIRECT", "SI_ER/ANY", "PIT/ANY", "NET_PAY/ANY");
        assertThat(ADMIN.queryForObject("""
                select debit_account || '/' || credit_account from pay.gl_mapping m
                  join pay.salary_component c on c.tenant_id = m.tenant_id and c.id = m.component_id
                 where m.tenant_id = ? and c.code = 'UI_EE'""", String.class, w.tenant())).isEqualTo("334/3386");
        assertThat(ADMIN.queryForList("select distinct chart_of_accounts from pay.gl_mapping where tenant_id = ?",
                String.class, w.tenant())).containsExactly("TT99");
        assertThat(ADMIN.queryForObject("select chart_of_accounts from pay.starter_template_application"
                + " where tenant_id = ?", String.class, w.tenant())).isEqualTo("TT99");
        assertThat(ADMIN.queryForObject("""
                select status from pay.salary_structure where tenant_id = ? and code = 'VN_FACTORY'""", String.class,
                w.tenant())).isEqualTo("DRAFT");
        int components = ADMIN.queryForObject("select count(*) from pay.salary_component where tenant_id = ?",
                Integer.class, w.tenant());

        String again = body(send(w.admin(), post("/api/v1/payroll/starter-template/apply"), """
                {"validFrom":"2027-01-01","legalEntityId":"%s"}""".formatted(w.le()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.components.created.length()").value(0))
                .andExpect(jsonPath("$.structures.created.length()").value(0))
                .andExpect(jsonPath("$.glMappings.created.length()").value(0)));
        assertThat(JsonPath.<List<String>>read(again, "$.structures.existing")).containsExactly("VN_OFFICE",
                "VN_FACTORY");
        assertThat(ADMIN.queryForObject("select count(*) from pay.salary_component where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(components);
        mvc.perform(get("/api/v1/payroll/starter-template/applications").with(as(w.admin())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(2));

        send(w.admin(), post("/api/v1/payroll/starter-template/apply"), """
                {"legalEntityId":"%s","chartOfAccounts":"QD48"}""".formatted(w.le()))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-chart-of-accounts"));
        send(w.viewer(), post("/api/v1/payroll/starter-template/apply"), "{}").andExpect(status().isForbidden());
    }
}
