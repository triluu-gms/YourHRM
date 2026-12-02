package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.io.ByteArrayInputStream;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.apache.poi.xssf.usermodel.XSSFWorkbook;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.api.ImportType.ImportContext;
import vn.yourhrm.core.api.ImportType.ImportRow;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.people.api.SeparationEvents.EmployeeTerminated;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * VSS declarations of a legal entity's month (BR-PAY-047, US-PAY-065..067): D02-LT lines for a salary change, hires
 * contributing from the hire month or the next, a termination; regeneration until the export, the Excel file with
 * People's identities, a new sequence after the export; TK1-TS for participants without an SI number; the C12-TS
 * import and its reconciliation with the month calculated by the kernel.
 */
class SiDeclarationIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate FEB = LocalDate.of(2027, 2, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    List<ImportType> importTypes;

    TestUser admin;
    UUID tenant;
    UUID le;

    void hire(Employee e, String no, LocalDate hire, String base, LocalDate end) throws Exception {
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, e.personId(), e.employmentId(), hire, false, "NEW", no,
                    "Nhân viên " + no, hire, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null,
                    null, null, List.of()));
            events.publishEvent(salary(e, hire, base, null));
            if (end != null) {
                events.publishEvent(new EmployeeTerminated(tenant, le, e.personId(), e.employmentId(), end, Ids.newId(),
                        null, "RESIGNATION", "EMPLOYEE_RESIGNATION", null, end, end, 0, "NONE", null, List.of(), end,
                        true, false));
            }
            return null;
        });
    }

    SalaryChanged salary(Employee e, LocalDate from, String base, UUID previous) {
        return new SalaryChanged(tenant, le, e.personId(), e.employmentId(), from, previous == null ? "HIRE" : "CHANGE",
                Ids.newId(), previous, "GROSS", "MONTHLY", new BigDecimal(base), null, List.of(), null, "VND", null,
                null, null, List.of(), "HIRE", null, from, null, null, null, null, null, false, null, false);
    }

    @Test
    void d02Tk1AndC12() throws Exception {
        tenant = FIX.tenant("pay-si-declarations");
        String suffix = tenant.toString().substring(24);
        le = FIX.legalEntity(tenant, "LE1");
        ADMIN.update("update core.legal_entity_version set si_unit_code = 'TS0001A' where legal_entity_id = ?", le);
        SimulationIT.law(tenant);
        TestLegalParameters.define(tenant, "VSS.FORM_VERSION", Map.of("D02_LT", "595-2017", "TK1_TS", "595-2017"));
        UUID role = FIX.role(tenant, "PAY_DECL", false, PayrollPermissions.SI_DECLARATION,
                PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        admin = FIX.user(tenant, "decl-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        PPL.numberSeries(tenant);
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        Employee a = PPL.employee(tenant, le, unit, "Lê", "An", LocalDate.of(2026, 6, 1));
        Employee b = PPL.employee(tenant, le, unit, "Lê", "Bình", LocalDate.of(2027, 2, 3));
        Employee c = PPL.employee(tenant, le, unit, "Lê", "Cường", LocalDate.of(2026, 1, 1));
        Employee d = PPL.employee(tenant, le, unit, "Lê", "Dũng", LocalDate.of(2027, 2, 22));
        hire(a, "A-" + suffix, LocalDate.of(2026, 6, 1), "20000000", null);
        hire(b, "B-" + suffix, LocalDate.of(2027, 2, 3), "15000000", null);
        hire(c, "C-" + suffix, LocalDate.of(2026, 1, 1), "18000000", LocalDate.of(2027, 2, 10));
        hire(d, "D-" + suffix, LocalDate.of(2027, 2, 22), "12000000", null);
        // A's SI salary rises from February
        UUID aFirst = ADMIN.queryForObject("select salary_record_id from pay.ext_hr_salary where employment_id = ?",
                UUID.class, a.employmentId());
        SimulationIT.in(admin, () -> {
            events.publishEvent(salary(a, FEB, "25000000", aFirst));
            return null;
        });

        // D02-LT of February 2027 (Monday-Friday: 20 working days)
        String gen = mvc.perform(post("/api/v1/payroll/si-declarations/generate").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","month":"2027-02-01","formCode":"D02_LT"}""".formatted(le)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("GENERATED"))
                .andExpect(jsonPath("$.siUnitCode").value("TS0001A"))
                .andExpect(jsonPath("$.lineCount").value(4))
                .andReturn().getResponse().getContentAsString();
        UUID decl = UUID.fromString(JsonPath.read(gen, "$.id"));
        Map<String, Object> byNo = new HashMap<>();
        List<Map<String, Object>> lines = JsonPath.read(gen, "$.lines");
        lines.forEach(l -> byNo.put(String.valueOf(l.get("employeeNo")).substring(0, 1), l));
        assertThat(byNo.get("A")).extracting(l -> ((Map<?, ?>) l).get("planCode")).isEqualTo("DC");
        assertThat(((Map<?, ?>) byNo.get("A")).get("changeType")).isEqualTo("ADJUST_UP");
        // B hired on 3 Feb contributes in February; D hired on 22 Feb only from March (15 days without work)
        assertThat(((Map<?, ?>) byNo.get("B")).get("fromMonth")).isEqualTo("2027-02-01");
        assertThat(((Map<?, ?>) byNo.get("D")).get("fromMonth")).isEqualTo("2027-03-01");
        // C left on 10 Feb after 8 working days: February is still contributed, decrease from March
        assertThat(((Map<?, ?>) byNo.get("C")).get("planCode")).isEqualTo("GH");
        assertThat(((Map<?, ?>) byNo.get("C")).get("fromMonth")).isEqualTo("2027-03-01");

        // regenerated in place until exported
        mvc.perform(post("/api/v1/payroll/si-declarations/generate").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","month":"2027-02-01"}""".formatted(le)))
                .andExpect(jsonPath("$.id").value(decl.toString())).andExpect(jsonPath("$.lineCount").value(4));
        byte[] file = mvc.perform(get("/api/v1/payroll/si-declarations/" + decl + "/file").with(as(admin)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsByteArray();
        try (XSSFWorkbook wb = new XSSFWorkbook(new ByteArrayInputStream(file))) {
            assertThat(wb.getSheetAt(0).getLastRowNum()).isEqualTo(6); // meta, blank, header + 4 lines
            assertThat(wb.getSheetAt(0).getRow(3).getCell(1).getStringCellValue()).startsWith("Lê");
        }
        mvc.perform(get("/api/v1/payroll/si-declarations/" + decl).with(as(admin)))
                .andExpect(jsonPath("$.status").value("EXPORTED"));
        // after the export: a new sequence with only what was not declared yet
        mvc.perform(post("/api/v1/payroll/si-declarations/generate").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","month":"2027-02-01"}""".formatted(le)))
                .andExpect(jsonPath("$.seqNo").value(2)).andExpect(jsonPath("$.lineCount").value(0));

        // TK1-TS: none of them has an SI number yet
        mvc.perform(post("/api/v1/payroll/si-declarations/generate").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalEntityId":"%s","month":"2027-02-01","formCode":"TK1_TS"}""".formatted(le)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.formCode").value("TK1_TS"))
                .andExpect(jsonPath("$.lineCount").value(4))
                .andExpect(jsonPath("$.lines[?(@.reasonCode=='REGISTRATION_OVERDUE')]").isNotEmpty());

        // C12-TS for February, reconciled with the month calculated by the kernel (no run posted yet)
        UUID group = UUID.fromString(JsonPath.read(mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"VP","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,"payDayMonthOffset":1,
                                 "stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andReturn().getResponse().getContentAsString(), "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        for (Employee e : List.of(a, b, c, d)) {
            ADMIN.update("""
                    insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                           valid_from, source)
                    values (?, ?, ?, ?, '2026-01-01', 'RULE')""", tenant, e.employmentId(), group, le);
        }
        ImportType c12 = importTypes.stream().filter(t -> "PAY_C12_TS".equals(t.definition().code())).findFirst()
                .orElseThrow();
        UUID job = Ids.newId();
        ImportContext ctx = new ImportContext(tenant, job, "PAY_C12_TS", "NORMAL", le, null, Set.of());
        // A: 25,000,000 x (8 + 17)% = 6,250,000 SI; B: 15,000,000 -> 3,750,000; C: 18,000,000 -> 4,500,000
        String[][] notice = {{"SI", "14500000"}, {"HI", "1"}};
        int n = 1;
        for (String[] r : notice) {
            Map<String, Object> v = new HashMap<>();
            v.put("contribution_month", FEB);
            v.put("fund_code", r[0]);
            v.put("amount", new BigDecimal(r[1]));
            int rowNo = n++;
            assertThat(SimulationIT.in(admin, () -> c12.validate(ctx, new ImportRow(rowNo, r[0], null, v)))).isEmpty();
            SimulationIT.in(admin, () -> c12.commit(ctx, new ImportRow(rowNo, r[0], null, v)));
        }
        mvc.perform(get("/api/v1/payroll/si-declarations/c12").param("legalEntityId", le.toString())
                        .param("month", "2027-02-01").with(as(admin)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("CALCULATED"))
                .andExpect(jsonPath("$.funds[?(@.fund=='SI')].payroll").value(14500000))
                .andExpect(jsonPath("$.funds[?(@.fund=='SI')].result").value("MATCH"))
                .andExpect(jsonPath("$.funds[?(@.fund=='HI')].result").value("AMOUNT_DIFFERS"))
                .andExpect(jsonPath("$.funds[?(@.fund=='UI')].result").value("MISSING_IN_NOTICE"));
    }
}
