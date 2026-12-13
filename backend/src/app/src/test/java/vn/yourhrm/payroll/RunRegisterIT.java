package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.io.ByteArrayInputStream;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.apache.poi.ss.usermodel.DataFormatter;
import org.apache.poi.ss.usermodel.Row;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.common.entitlement.Entitlements.Access;
import vn.yourhrm.support.TestEntitlements;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The payroll register and variance report of a run (BR-PAY-075, US-PAY-035): the register with the chosen component
 * columns, the summaries by legal entity / org unit / cost centre and the signature block, as JSON and Excel; the
 * variance against the previous approved run of the pay group per employee and component with the threshold; the run
 * gate (404 outside the scope) and masking (403 {@code pay-masked}, the read audited otherwise).
 */
class RunRegisterIT extends PayoutTestBase {

    static final LocalDate FEB1 = LocalDate.of(2027, 2, 1);
    static final LocalDate FEB28 = LocalDate.of(2027, 2, 28);

    @Test
    void registerWithSummariesSignaturesAndExcel() throws Exception {
        World w = world("pay-register");
        String run = "/api/v1/payroll/runs/" + w.run();

        mvc.perform(get(run + "/register").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.runId").value(w.run().toString()))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.columns[0].code").value("BASE_SALARY"))
                .andExpect(jsonPath("$.columns.length()").value(6))
                .andExpect(jsonPath("$.rows[0].employeeNo").value(w.emps().get(0).no()))
                .andExpect(jsonPath("$.rows[0].components.BASE_SALARY").value(20000000.0))
                .andExpect(jsonPath("$.rows[0].orgUnitCode").value("U1"))
                .andExpect(jsonPath("$.total.headcount").value(3))
                .andExpect(jsonPath("$.total.amounts.gross").value(45000000.0))
                .andExpect(jsonPath("$.total.components.SI_EE").value(4725000.0))
                .andExpect(jsonPath("$.byLegalEntity.length()").value(1))
                .andExpect(jsonPath("$.byLegalEntity[0].id").value(w.le().toString()))
                .andExpect(jsonPath("$.byOrgUnit.length()").value(1))
                .andExpect(jsonPath("$.byOrgUnit[0].code").value("U1"))
                .andExpect(jsonPath("$.byOrgUnit[0].headcount").value(3))
                // each fixture employee has its own (unknown to Core) cost centre: three groups without a name
                .andExpect(jsonPath("$.byCostCentre.length()").value(3))
                .andExpect(jsonPath("$.signatures[0].role").value("PREPARED"))
                .andExpect(jsonPath("$.signatures[1].role").value("CHECKED"))
                .andExpect(jsonPath("$.signatures[1].at").isNotEmpty())
                .andExpect(jsonPath("$.signatures[2].role").value("APPROVED"))
                .andExpect(jsonPath("$.signatures[2].at").isNotEmpty());
        assertThat(sensitiveReads(w, w.pay())).isEqualTo(1);

        // chosen columns, in the chosen order; unknown codes ignored
        mvc.perform(get(run + "/register").param("components", "NET_PAY,UNKNOWN,BASE_SALARY").with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.columns.length()").value(2))
                .andExpect(jsonPath("$.columns[0].code").value("NET_PAY"))
                .andExpect(jsonPath("$.columns[1].code").value("BASE_SALARY"));

        byte[] xlsx = mvc.perform(get(run + "/register/xlsx").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(content().contentType(
                        "application/vnd.openxmlformats-officedocument.spreadsheetml.sheet"))
                .andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            List<String> lines = text(wb, 0);
            assertThat(lines.getFirst()).isEqualTo("BẢNG THANH TOÁN TIỀN LƯƠNG THÁNG 01/2027");
            assertThat(lines).anyMatch(l -> l.contains(w.emps().get(0).no()) && l.contains("20.000.000"));
            assertThat(lines).anyMatch(l -> l.contains("Tổng cộng (3)") && l.contains("45.000.000"));
            assertThat(lines).anyMatch(l -> l.contains("NGƯỜI LẬP BIỂU") && l.contains("NGƯỜI PHÊ DUYỆT"));
            assertThat(text(wb, 1)).contains("Theo pháp nhân", "Theo phòng ban", "Theo trung tâm chi phí");
        }

        // an ended payroll subscription still answers the reports (read-only); never subscribed: refused
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.READ_ONLY);
        mvc.perform(get(run + "/register").with(as(w.pay()))).andExpect(status().isOk());
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.NONE);
        mvc.perform(get(run + "/variance").with(as(w.pay()))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("feature-not-entitled"));
        TestEntitlements.set(w.tenant(), "module.pay", w.le(), Access.ENABLED);

        // outside the scope: the run looks unknown
        mvc.perform(get(run + "/register").with(as(w.otherLe()))).andExpect(status().isNotFound());
        mvc.perform(get(run + "/variance/xlsx").with(as(w.otherLe()))).andExpect(status().isNotFound());

        // masked pay: no export, nothing audited
        UUID maskedRole = FIX.role(w.tenant(), "PAY_REG_MASKED", false, PayrollPermissions.RUN_VIEW);
        ADMIN.update("update core.role_permission set field_mask_level = 'PII_AND_PAY' where role_id = ?",
                maskedRole);
        TestUser masked = FIX.user(w.tenant(), "register-masked-" + w.suffix() + "@test.local");
        FIX.assign(masked, maskedRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        mvc.perform(get(run + "/register/xlsx").with(as(masked))).andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("pay-masked"));
        mvc.perform(get(run + "/variance").with(as(masked))).andExpect(status().isForbidden());
        assertThat(sensitiveReads(w, masked)).isZero();

        // the first run of the pay group has nothing to compare with
        mvc.perform(get(run + "/variance").with(as(w.pay()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.previous").doesNotExist())
                .andExpect(jsonPath("$.thresholdPct").value(30))
                .andExpect(jsonPath("$.employees.length()").value(0));
    }

    @Test
    void varianceAgainstThePreviousApprovedRunWithTheThreshold() throws Exception {
        World w = world("pay-variance");
        UUID unit = ADMIN.queryForObject("select org_unit_id from pay.run_employee where run_id = ? limit 1",
                UUID.class, w.run());
        UUID feb = RunFixtures.period(ADMIN, w.tenant(), w.group(), FEB1, FEB28);
        UUID run2 = RunFixtures.run(ADMIN, w.tenant(), w.group(), feb, w.le(), "CALCULATED");
        Emp a = w.emps().get(0);
        Emp b = w.emps().get(1);
        // A: base 20 -> 24 M (+20%), net 17.5 -> 21.5 M (+22.86%); B unchanged; C left
        result(w.tenant(), w.le(), run2, unit, FEB1, a.no(), a.employee(), "24000000", "2100000", "400000", "4300000",
                "400000");
        result(w.tenant(), w.le(), run2, unit, FEB1, b.no(), b.employee(), "15000000", "1575000", "0", "3225000",
                "300000");
        String run = "/api/v1/payroll/runs/" + run2;

        mvc.perform(get(run + "/variance").param("thresholdPct", "10").with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.previous.id").value(w.run().toString()))
                .andExpect(jsonPath("$.previous.periodMonth").value("2027-01-01"))
                .andExpect(jsonPath("$.thresholdPct").value(10))
                .andExpect(jsonPath("$.employees.length()").value(3))
                .andExpect(jsonPath("$.flaggedEmployees").value(2))
                .andExpect(jsonPath("$.employees[?(@.employeeNo == '%s')].change".formatted(a.no())).value("CHANGED"))
                .andExpect(jsonPath("$.employees[?(@.employeeNo == '%s')].deltaNet".formatted(a.no()))
                        .value(4000000.0))
                .andExpect(jsonPath("$.employees[?(@.employeeNo == '%s')].deltaNetPct".formatted(a.no()))
                        .value(22.86))
                .andExpect(jsonPath("$.employees[?(@.employeeNo == '%s')].change".formatted(b.no()))
                        .value("UNCHANGED"))
                .andExpect(jsonPath("$.employees[?(@.employeeNo == '%s')].flagged".formatted(b.no())).value(false))
                .andExpect(jsonPath("$.employees[?(@.employeeNo == '%s')].change"
                        .formatted(w.emps().get(2).no())).value("LEFT"))
                // A: BASE_SALARY and NET_PAY changed; C: its five non-zero components removed
                .andExpect(jsonPath("$.lines.length()").value(7))
                .andExpect(jsonPath("$.flaggedLines").value(7))
                .andExpect(jsonPath("$.lines[?(@.employeeNo == '%s' && @.componentCode == 'BASE_SALARY')].deltaPct"
                        .formatted(a.no())).value(20.0));

        // a higher threshold: only the leaver stays flagged
        mvc.perform(get(run + "/variance").param("thresholdPct", "25").with(as(w.pay())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.flaggedEmployees").value(1))
                .andExpect(jsonPath("$.flaggedLines").value(5));
        mvc.perform(get(run + "/variance").param("thresholdPct", "-1").with(as(w.pay())))
                .andExpect(status().isUnprocessableContent());

        byte[] xlsx = mvc.perform(get(run + "/variance/xlsx").param("thresholdPct", "10").param("lang", "en")
                        .with(as(w.pay())))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(xlsx))) {
            assertThat(text(wb, 0).getFirst()).startsWith("PAYROLL VARIANCE REPORT 02/2027");
            assertThat(text(wb, 0)).anyMatch(l -> l.startsWith(a.no() + "|") && l.contains("4.000.000")
                    && l.contains("22.86%"));
            assertThat(text(wb, 1)).anyMatch(l -> l.contains("BASE_SALARY") && l.contains("Removed"));
        }
    }

    int sensitiveReads(World w, TestUser user) {
        return ADMIN.queryForObject("""
                select count(*) from audit.audit_event
                 where tenant_id = ? and action = 'READ_SENSITIVE' and is_sensitive_read
                   and object_type = 'payroll_run' and object_id = ? and actor_id = ?""", Integer.class, w.tenant(),
                w.run(), user.userId());
    }

    static List<String> text(XSSFWorkbook wb, int sheet) {
        DataFormatter f = new DataFormatter();
        List<String> out = new ArrayList<>();
        for (Row r : wb.getSheetAt(sheet)) {
            StringBuilder sb = new StringBuilder();
            for (int c = 0; c < r.getLastCellNum(); c++) {
                if (c > 0) {
                    sb.append('|');
                }
                sb.append(r.getCell(c) == null ? "" : f.formatCellValue(r.getCell(c)));
            }
            out.add(sb.toString());
        }
        return out;
    }
}
