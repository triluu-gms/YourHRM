package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.core.api.ImportType;
import vn.yourhrm.core.api.ImportType.ImportContext;
import vn.yourhrm.core.api.ImportType.ImportRow;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.api.SiContributionHistory;
import vn.yourhrm.payroll.internal.application.si.SiLedgerService;
import vn.yourhrm.payroll.internal.domain.calc.CalcResult.Contribution;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * The SI contribution history (US-PAY-064, IF-PAY-P-08): the opening-balance load {@code OB_SI_HISTORY}, the
 * posting of an approved run (OPENING months kept), manual adjustments superseding the current row, the years of
 * contribution for other modules, {@code pay.SiContributionPosted} and the data scope.
 */
class SiLedgerIT extends IntegrationTest {

    static final LocalDate GO_LIVE = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    List<ImportType> importTypes;

    @Autowired
    SiLedgerService ledger;

    @Autowired
    SiContributionHistory history;

    static Map<String, Object> row(String no, String month, String type, String status, String basis, String eeRate,
            String erRate, String ee, String er) {
        Map<String, Object> m = new HashMap<>();
        m.put("employee_no", no);
        m.put("contribution_month", LocalDate.parse(month));
        m.put("insurance_type", type);
        m.put("status", status);
        m.put("basis_amount", new BigDecimal(basis));
        m.put("ee_rate", eeRate == null ? null : new BigDecimal(eeRate));
        m.put("er_rate", erRate == null ? null : new BigDecimal(erRate));
        m.put("ee_amount", new BigDecimal(ee));
        m.put("er_amount", new BigDecimal(er));
        m.put("si_unit_code", "TS0001A");
        return m;
    }

    @Test
    void openingRunPostingAdjustmentsAndYears() throws Exception {
        UUID tenant = FIX.tenant("pay-si-ledger");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_SI", false, PayrollPermissions.SI_VIEW, PayrollPermissions.SI_UPDATE,
                PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        TestUser admin = FIX.user(tenant, "si-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "si-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        String no = "SI-" + suffix;
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, GO_LIVE.minusYears(2), false,
                    "NEW", no, "Lê Văn Sổ", GO_LIVE.minusYears(2), null, null, "EMPLOYEE", null, null, null, null,
                    null, null, null, null, null, null, List.of()));
            return null;
        });

        // opening balance: two pre-go-live months
        ImportType ob = importTypes.stream().filter(t -> "OB_SI_HISTORY".equals(t.definition().code())).findFirst()
                .orElseThrow();
        UUID job = Ids.newId();
        ImportContext ctx = new ImportContext(tenant, job, "OB_SI_HISTORY", "OPENING_BALANCE", le, GO_LIVE, Set.of());
        ImportContext normal = new ImportContext(tenant, job, "OB_SI_HISTORY", "NORMAL", le, GO_LIVE, Set.of());
        List<Map<String, Object>> rows = List.of(
                row(no, "2026-11-01", "SI", "CONTRIBUTE", "10000000", "8", "17", "800000", "1700000"),
                row(no, "2026-11-01", "UI", "CONTRIBUTE", "10000000", "1", "1", "100000", "100000"),
                row(no, "2026-12-01", "SI", "EXEMPT", "10000000", null, null, "0", "0"));
        assertThat(SimulationIT.in(admin, () -> ob.validate(normal, new ImportRow(1, "k", null, rows.get(0)))))
                .extracting(ImportType.RowMessage::code).containsExactly("opening-balance-mode-required");
        Map<String, Object> afterGoLive = row(no, "2027-01-01", "SI", "CONTRIBUTE", "1", "8", "17", "0", "0");
        assertThat(SimulationIT.in(admin, () -> ob.validate(ctx, new ImportRow(1, "k", null, afterGoLive))))
                .extracting(ImportType.RowMessage::code).containsExactly("month-not-before-go-live");
        for (int i = 0; i < rows.size(); i++) {
            int n = i;
            assertThat(SimulationIT.in(admin, () -> ob.validate(ctx, new ImportRow(n + 1, "k" + n, null,
                    rows.get(n))))).isEmpty();
            assertThat(SimulationIT.in(admin, () -> ob.commit(ctx, new ImportRow(n + 1, "k" + n, null,
                    rows.get(n)))).action()).isEqualTo("CREATED");
        }
        // the same values again: a no-op; different ones: refused
        assertThat(SimulationIT.in(admin, () -> ob.commit(ctx, new ImportRow(1, "k0", null, rows.get(0)))).action())
                .isEqualTo("UPDATED");
        Map<String, Object> changed = new HashMap<>(rows.get(0));
        changed.put("basis_amount", new BigDecimal("12000000"));
        assertThat(SimulationIT.in(admin, () -> ob.validate(ctx, new ImportRow(1, "k0", null, changed))))
                .extracting(ImportType.RowMessage::code).containsExactly("opening-exists");
        assertThat(SimulationIT.in(admin, () -> ob.committedTotals(ctx, List.of())).getFirst().value())
                .isEqualByComparingTo("2700000");

        // an approved run posts January and December; December stays as loaded (OPENING)
        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"SIG","nameVi":"Nhóm BHXH","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(GO_LIVE));
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, 'R-1', ?, ?, ?, '2027-01-01', 'REGULAR', '2027-01-01') returning id""", UUID.class,
                tenant, group, period, le);
        List<Contribution> january = List.of(
                new Contribution("SI", "CONTRIBUTE", null, new BigDecimal("12000000"), new BigDecimal("46800000"),
                        new BigDecimal("8"), new BigDecimal("17"), new BigDecimal("960000"),
                        new BigDecimal("2040000")),
                new Contribution("UI", "CONTRIBUTE", null, new BigDecimal("12000000"), new BigDecimal("99200000"),
                        new BigDecimal("1"), new BigDecimal("1"), new BigDecimal("120000"),
                        new BigDecimal("120000")));
        SimulationIT.in(admin, () -> ledger.post(new SiLedgerService.Posting(run, null, employment, person, le,
                "TS0001A", GO_LIVE, january, "SINGLE", 1L)));
        List<String> kept = SimulationIT.in(admin, () -> ledger.post(new SiLedgerService.Posting(run, null,
                employment, person, le, "TS0001A", LocalDate.of(2026, 12, 1), List.of(new Contribution("SI",
                        "CONTRIBUTE", null, BigDecimal.ONE, null, null, null, BigDecimal.ZERO, BigDecimal.ZERO)),
                "SINGLE", 1L)));
        assertThat(kept).containsExactly("SI");

        // SI: Nov (contribute) + Dec (maternity, counted) + Jan = 3 months; UI: Nov + Jan = 2
        SiContributionHistory.Years years = SimulationIT.in(admin, () -> history.years(person, GO_LIVE));
        assertThat(years.siMonths()).isEqualTo(3);
        assertThat(years.uiMonths()).isEqualTo(2);
        assertThat(years.siYears()).isEqualByComparingTo("0.25");

        // a manual adjustment supersedes January SI
        String list = mvc.perform(get("/api/v1/payroll/si-contributions").param("employmentId",
                employment.toString()).with(as(admin))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(5)).andReturn().getResponse().getContentAsString();
        String janSi = JsonPath.read(list, "$[?(@.contributionMonth=='2027-01-01' && @.insuranceType=='SI')].id")
                .toString().replaceAll("[\\[\\]\"]", "");
        mvc.perform(post("/api/v1/payroll/si-contributions/" + janSi + "/adjustments").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"status\":\"NO_CONTRIBUTION\",\"exemptionReasonCode\":\"NONWORK_DAYS\",\"version\":0}"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.source").value("ADJUSTMENT"))
                .andExpect(jsonPath("$.eeAmount").value(0));
        mvc.perform(post("/api/v1/payroll/si-contributions/" + janSi + "/adjustments").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"basisAmount\":1,\"version\":1}"))
                .andExpect(status().isConflict());
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where tenant_id = ? and employment_id = ?
                   and contribution_month = '2027-01-01' and insurance_type = 'SI'""", Integer.class, tenant,
                employment)).isEqualTo(2);
        mvc.perform(get("/api/v1/payroll/si-contributions/years").param("employmentId", employment.toString())
                .param("asOf", "2027-01-31").with(as(admin))).andExpect(jsonPath("$.siMonths").value(2));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.outbox_event where tenant_id = ? and event_type = 'pay.SiContributionPosted'""",
                Integer.class, tenant)).isEqualTo(6);

        // scope; then the opening load is rolled back (no run calculated yet)
        mvc.perform(get("/api/v1/payroll/si-contributions").param("employmentId", employment.toString())
                .with(as(other))).andExpect(status().isNotFound());
        assertThat(SimulationIT.in(admin, () -> ob.undoBlockers(ctx, List.of()))).isEmpty();
        SimulationIT.in(admin, () -> {
            ob.undo(ctx, List.of());
            return null;
        });
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.si_contribution where tenant_id = ? and source = 'OPENING'""", Integer.class,
                tenant)).isZero();
    }
}
