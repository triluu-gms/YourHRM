package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.math.RoundingMode;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Retro pay taxed in its origin month (BR-PAY-064, Payroll P2 Dev3). As {@link RetroPayIT}: January is approved at
 * 20,000,000, the salary is raised from 1 January to 22,000,000 and February pays the retro. With the legal entity on
 * ORIGIN_MONTH from February, February's PIT base leaves the retro out, January's PIT is recalculated with the delta
 * and the difference is withheld as a PIT_RETRO deduction; the setting is append-only and PAYMENT_MONTH by default.
 */
class PitRetroIT extends RunWorldSupport {

    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);
    static final String API = "/api/v1/payroll/pit/retro";

    org.springframework.test.web.servlet.ResultActions setting(TestUser u, World w, String mode, String from)
            throws Exception {
        return postJson(u, API + "/settings", """
                {"legalEntityId":"%s","mode":"%s","effectiveFrom":"%s"}""".formatted(w.le(), mode, from));
    }

    @Test
    void originMonthRecalculatesJanuaryAndWithholdsTheDifference() throws Exception {
        World w = world("pay-pit-retro");
        Emp a = w.emp();
        UUID role = FIX.role(w.tenant(), "PAY_PIT_RETRO", false, PayrollPermissions.PIT_RETRO,
                PayrollPermissions.PIT_VIEW);
        TestUser cb = FIX.user(w.tenant(), "pitretro-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // default: PAYMENT_MONTH; the pay user cannot configure
        mvc.perform(get(API + "/settings").param("legalEntityId", w.le().toString()).param("asOfMonth", "2027-02-01")
                .with(as(cb))).andExpect(status().isOk()).andExpect(jsonPath("$.currentMode").value("PAYMENT_MONTH"));
        setting(w.pay(), w, "ORIGIN_MONTH", "2027-02-01").andExpect(status().isForbidden());
        setting(cb, w, "SOMETIMES", "2027-02-01").andExpect(status().isUnprocessableEntity());
        setting(cb, w, "ORIGIN_MONTH", "2027-02-01").andExpect(status().isOk())
                .andExpect(jsonPath("$.currentMode").value("ORIGIN_MONTH"));
        setting(cb, w, "PAYMENT_MONTH", "2027-02-01").andExpect(status().isConflict());
        mvc.perform(get(API + "/settings").param("legalEntityId", w.le().toString()).param("asOfMonth", "2027-01-01")
                .with(as(cb))).andExpect(status().isOk()).andExpect(jsonPath("$.currentMode").value("PAYMENT_MONTH"));

        closeAttendance(w, JAN1, 26, null);
        UUID jan = run(w, JAN1, "REGULAR");
        approve(w, jan);
        BigDecimal janTax = ADMIN.queryForObject("select pit_amount from pay.pit_withholding where run_id = ?",
                BigDecimal.class, jan);

        salaryChange(w, a, JAN1, "22000000");
        closeAttendance(w, FEB1, 26, null);
        UUID feb = run(w, FEB1, "REGULAR");
        calculate(w, feb).andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CALCULATED"));
        BigDecimal baseDelta = new BigDecimal("22000000").subtract(new BigDecimal("20000000"));
        BigDecimal recalcDelta = ADMIN.queryForObject("""
                select taxable_delta_amount from pay.pit_retro_recalc where run_id = ?""", BigDecimal.class, feb);
        assertThat(recalcDelta).isEqualByComparingTo(baseDelta.setScale(0, RoundingMode.HALF_UP));
        Map<String, Object> rc = ADMIN.queryForMap("select * from pay.pit_retro_recalc where run_id = ?", feb);
        assertThat((BigDecimal) rc.get("original_tax_amount")).isEqualByComparingTo(janTax);
        BigDecimal taxDelta = (BigDecimal) rc.get("tax_delta_amount");
        assertThat(taxDelta).isPositive();
        String janTaxMonth = ADMIN.queryForObject("select tax_month::text from pay.payroll_run where id = ?",
                String.class, jan);
        String febTaxMonth = ADMIN.queryForObject("select tax_month::text from pay.payroll_run where id = ?",
                String.class, feb);
        assertThat(rc.get("origin_month").toString()).isEqualTo(janTaxMonth);
        // February's PIT base leaves the retro out; the difference is a deduction of the run
        assertThat(ADMIN.queryForObject("select gross_taxable_amount from pay.pit_withholding where run_id = ?",
                BigDecimal.class, feb)).isEqualByComparingTo("22000000");
        assertThat(ADMIN.queryForObject("""
                select amount from pay.result_line where run_id = ? and component_code = 'PIT_RETRO'""",
                BigDecimal.class, feb)).isEqualByComparingTo(taxDelta);
        assertThat(ADMIN.queryForObject("""
                select taxable_amount from pay.result_line where run_id = ? and component_code = 'PIT_RETRO_BASE'""",
                BigDecimal.class, feb)).isEqualByComparingTo(baseDelta.negate());

        // a recalculation rewrites, never duplicates; not reported before the run is frozen
        calculate(w, feb).andExpect(status().isOk());
        assertThat(ADMIN.queryForObject("select count(*) from pay.pit_retro_recalc where run_id = ?", Integer.class,
                feb)).isOne();
        mvc.perform(get(API + "/recalculations").param("legalEntityId", w.le().toString())
                .param("fromMonth", "2027-01-01").param("toMonth", "2027-12-01").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(0));
        postJson(w.pay(), BASE + "/" + feb + "/reproduce", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.matched").value(1));

        postJson(w.pay(), BASE + "/" + feb + "/submit", "").andExpect(status().isOk());
        mvc.perform(get(API + "/recalculations").param("legalEntityId", w.le().toString())
                .param("fromMonth", "2027-01-01").param("toMonth", "2027-12-01").with(as(cb)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(1))
                .andExpect(jsonPath("$.rows[0].originMonth").value(janTaxMonth))
                .andExpect(jsonPath("$.rows[0].paymentMonth").value(febTaxMonth))
                .andExpect(jsonPath("$.taxDelta").value(taxDelta.doubleValue()));
    }

    /**
     * PAY-P2-18: the origin month's 05/KK was exported before the paying run; its approval adds a supplementary DRAFT
     * return of the origin period with the full corrected figures (the retro delta and the PIT difference), exported
     * as any supplementary; the payment month's return leaves the retro out.
     */
    @Test
    void approvalAddsASupplementaryReturnForAFiledOriginMonth() throws Exception {
        World w = world("pay-pit-retro-05kk");
        Emp a = w.emp();
        UUID role = FIX.role(w.tenant(), "PAY_PIT_RETRO_KK", false, PayrollPermissions.PIT_RETRO,
                PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_DECLARATION);
        TestUser cb = FIX.user(w.tenant(), "pitretrokk-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        ADMIN.update("update core.legal_entity_version set tax_authority_code = '10101' where legal_entity_id = ?",
                w.le());
        vn.yourhrm.support.TestLegalParameters.define(w.tenant(), "PIT.FORM_VERSION",
                Map.of("05_KK", Map.of("version", "2.5.3", "formId", "953")));
        setting(cb, w, "ORIGIN_MONTH", "2027-02-01").andExpect(status().isOk());

        closeAttendance(w, JAN1, 26, null);
        UUID jan = run(w, JAN1, "REGULAR");
        approve(w, jan);
        String janTaxMonth = ADMIN.queryForObject("select tax_month::text from pay.payroll_run where id = ?",
                String.class, jan);
        BigDecimal janTax = ADMIN.queryForObject("select pit_amount from pay.pit_withholding where run_id = ?",
                BigDecimal.class, jan);
        String kk = "/api/v1/payroll/pit/declarations";
        String filed = postJson(cb, kk + "/generate?legalEntityId=" + w.le() + "&month=" + janTaxMonth, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.triggerSource").value("MANUAL"))
                .andReturn().getResponse().getContentAsString();
        UUID filedId = UUID.fromString(com.jayway.jsonpath.JsonPath.read(filed, "$.id"));
        mvc.perform(get(kk + "/" + filedId + "/xml").with(as(cb))).andExpect(status().isOk());

        salaryChange(w, a, JAN1, "22000000");
        closeAttendance(w, FEB1, 26, null);
        UUID feb = run(w, FEB1, "REGULAR");
        approve(w, feb);
        Map<String, Object> rc = ADMIN.queryForMap("select * from pay.pit_retro_recalc where run_id = ?", feb);
        BigDecimal taxDelta = (BigDecimal) rc.get("tax_delta_amount");
        assertThat(taxDelta).isPositive();

        Map<String, Object> sup = ADMIN.queryForMap("""
                select * from pay.pit_declaration where tenant_id = ? and period_start_month = cast(? as date)
                   and supplement_seq = 1""", w.tenant(), janTaxMonth);
        assertThat(sup.get("status")).isEqualTo("DRAFT");
        assertThat(sup.get("is_supplementary")).isEqualTo(true);
        assertThat(sup.get("trigger_source")).isEqualTo("PIT_RETRO");
        assertThat(sup.get("trigger_run_id")).isEqualTo(feb);
        assertThat((BigDecimal) sup.get("pit_total")).isEqualByComparingTo(janTax.add(taxDelta));
        assertThat((BigDecimal) sup.get("taxable_income_total")).isEqualByComparingTo("22000000");
        UUID supId = (UUID) sup.get("id");
        mvc.perform(get(kk + "/" + supId).with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("DRAFT"))
                .andExpect(jsonPath("$.retro.count").value(1))
                .andExpect(jsonPath("$.retro.taxDelta").value(taxDelta.doubleValue()));
        assertThat(mvc.perform(get(kk + "/" + supId + "/xml").with(as(cb))).andExpect(status().isOk())
                .andReturn().getResponse().getContentAsString()).contains("<loaiTKhai>B</loaiTKhai>");
        mvc.perform(get(kk + "/" + supId).with(as(cb))).andExpect(jsonPath("$.status").value("EXPORTED"));

        // the payment month's return leaves the retro out (taxed in the origin month)
        String febTaxMonth = ADMIN.queryForObject("select tax_month::text from pay.payroll_run where id = ?",
                String.class, feb);
        postJson(cb, kk + "/generate?legalEntityId=" + w.le() + "&month=" + febTaxMonth, "")
                .andExpect(status().isOk()).andExpect(jsonPath("$.taxableTotal").value(22000000))
                .andExpect(jsonPath("$.retro.count").value(0));
    }
}
