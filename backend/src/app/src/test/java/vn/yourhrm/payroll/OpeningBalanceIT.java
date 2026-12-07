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
import vn.yourhrm.payroll.internal.domain.component.CanonicalJson;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Payroll opening balances (US-PAY-103, 105..108; BR-PAY-122): the year to date (OB_YTD_PAYROLL) with its monthly
 * control totals and the cross-check with the SI history, the opening loans (OB_LOAN), the reconciliation report and
 * its sign-off, the comparison element codes, and the lock once the first REGULAR run of the legal entity is approved.
 */
class OpeningBalanceIT extends IntegrationTest {

    static final LocalDate GO_LIVE = LocalDate.of(2027, 4, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    List<ImportType> importTypes;

    ImportType type(String code) {
        return importTypes.stream().filter(t -> code.equals(t.definition().code())).findFirst().orElseThrow();
    }

    static Map<String, Object> ytd(String no, String month, String gross, String siEe, String pit, String net) {
        Map<String, Object> m = new HashMap<>();
        m.put("employee_no", no);
        m.put("balance_month", LocalDate.parse(month));
        m.put("gross", new BigDecimal(gross));
        m.put("taxable", new BigDecimal(gross));
        m.put("si_ee", new BigDecimal(siEe));
        m.put("pit_withheld", new BigDecimal(pit));
        m.put("net", new BigDecimal(net));
        return m;
    }

    @Test
    void openingBalancesAreLoadedReconciledSignedOffAndLocked() throws Exception {
        UUID tenant = FIX.tenant("pay-opening");
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_OB", false, PayrollPermissions.OPENING_LOAD,
                PayrollPermissions.OPENING_SIGNOFF, PayrollPermissions.SI_VIEW, PayrollPermissions.SI_UPDATE,
                PayrollPermissions.LOAN_VIEW, PayrollPermissions.LOAN_UPDATE, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH);
        TestUser admin = FIX.user(tenant, "ob-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "ob-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        String no = "OB-" + suffix;
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, LocalDate.of(2025, 6, 1), false,
                    "NEW", no, "Phạm Văn Đầu", LocalDate.of(2025, 6, 1), null, null, "EMPLOYEE", null, null, null,
                    null, null, null, null, null, null, null, List.of()));
            return null;
        });

        // the SI history of January first (the year to date is checked against it)
        ImportType si = type("OB_SI_HISTORY");
        ImportContext siCtx = new ImportContext(tenant, Ids.newId(), "OB_SI_HISTORY", "OPENING_BALANCE", le, GO_LIVE,
                Set.of());
        Map<String, Object> siRow = SiLedgerIT.row(no, "2027-01-01", "SI", "CONTRIBUTE", "10000000", "8", "17",
                "800000", "1700000");
        assertThat(SimulationIT.in(admin, () -> si.commit(siCtx, new ImportRow(1, "s1", null, siRow))).action())
                .isEqualTo("CREATED");

        // OB_YTD_PAYROLL: January (SI differs from the history: a warning) and February; March is missing
        ImportType ytd = type("OB_YTD_PAYROLL");
        UUID ytdJob = Ids.newId();
        ImportContext ctx = new ImportContext(tenant, ytdJob, "OB_YTD_PAYROLL", "OPENING_BALANCE", le, GO_LIVE,
                Set.of());
        ImportContext normal = new ImportContext(tenant, ytdJob, "OB_YTD_PAYROLL", "NORMAL", le, GO_LIVE, Set.of());
        Map<String, Object> jan = ytd(no, "2027-01-01", "20000000", "900000", "440000", "17460000");
        Map<String, Object> feb = ytd(no, "2027-02-01", "20000000", "800000", "440000", "17560000");
        assertThat(SimulationIT.in(admin, () -> ytd.validate(normal, new ImportRow(1, "y1", null, jan))))
                .extracting(ImportType.RowMessage::code).containsExactly("opening-balance-mode-required");
        Map<String, Object> lastYear = ytd(no, "2026-12-01", "1", "0", "0", "1");
        assertThat(SimulationIT.in(admin, () -> ytd.validate(ctx, new ImportRow(1, "y0", null, lastYear))))
                .extracting(ImportType.RowMessage::code).containsExactly("month-not-in-tax-year");
        assertThat(SimulationIT.in(admin, () -> ytd.validate(ctx, new ImportRow(1, "y1", null, jan))))
                .extracting(ImportType.RowMessage::code).containsExactly("si-history-mismatch");
        assertThat(SimulationIT.in(admin, () -> ytd.validate(ctx, new ImportRow(2, "y2", null, feb)))).isEmpty();
        assertThat(SimulationIT.in(admin, () -> ytd.commit(ctx, new ImportRow(1, "y1", null, jan))).action())
                .isEqualTo("CREATED");
        assertThat(SimulationIT.in(admin, () -> ytd.commit(ctx, new ImportRow(2, "y2", null, feb))).action())
                .isEqualTo("CREATED");
        assertThat(SimulationIT.in(admin, () -> ytd.commit(ctx, new ImportRow(1, "y1", null, jan))).action())
                .isEqualTo("UPDATED");
        Map<String, Object> changed = new HashMap<>(jan);
        changed.put("net", new BigDecimal("17000000"));
        assertThat(SimulationIT.in(admin, () -> ytd.validate(ctx, new ImportRow(1, "y1", null, changed))))
                .extracting(ImportType.RowMessage::code).contains("opening-exists");
        List<ImportType.ReconciliationValue> staged = ytd.stagedTotals(ctx, List.of(new ImportRow(1, "y1", null, jan),
                new ImportRow(2, "y2", null, feb)));
        List<ImportType.ReconciliationValue> committed = SimulationIT.in(admin, () -> ytd.committedTotals(ctx,
                List.of()));
        assertThat(committed).hasSize(8).hasSameSizeAs(staged);
        for (ImportType.ReconciliationValue s : staged) {
            assertThat(committed).filteredOn(v -> v.checkCode().equals(s.checkCode()) && v.grainKey().equals(s.grainKey()))
                    .singleElement().satisfies(v -> assertThat(v.value()).isEqualByComparingTo(s.value()));
        }
        assertThat(committed).filteredOn(v -> "YTD_NET".equals(v.checkCode()) && "2027-02".equals(v.grainKey()))
                .singleElement().satisfies(v -> assertThat(v.value()).isEqualByComparingTo("17560000"));

        // OB_LOAN: 4,000,000 left of 10,000,000, 1,500,000 a month from the go-live month
        ImportType loan = type("OB_LOAN");
        ImportContext loanCtx = new ImportContext(tenant, Ids.newId(), "OB_LOAN", "OPENING_BALANCE", le, GO_LIVE,
                Set.of());
        Map<String, Object> l = new HashMap<>();
        l.put("employee_no", no);
        l.put("loan_no", "VAY-OB-" + suffix);
        l.put("loan_type", "LOAN");
        l.put("principal_amount", new BigDecimal("10000000"));
        l.put("outstanding_amount", new BigDecimal("4000000"));
        l.put("installment_amount", new BigDecimal("1500000"));
        l.put("next_deduction_month", GO_LIVE);
        l.put("disbursed_date", LocalDate.of(2026, 6, 15));
        Map<String, Object> early = new HashMap<>(l);
        early.put("next_deduction_month", LocalDate.of(2027, 3, 1));
        assertThat(SimulationIT.in(admin, () -> loan.validate(loanCtx, new ImportRow(1, "l0", null, early))))
                .extracting(ImportType.RowMessage::code).containsExactly("invalid-next-month");
        assertThat(SimulationIT.in(admin, () -> loan.validate(loanCtx, new ImportRow(1, "l1", null, l)))).isEmpty();
        assertThat(SimulationIT.in(admin, () -> loan.commit(loanCtx, new ImportRow(1, "l1", null, l))).action())
                .isEqualTo("CREATED");
        assertThat(ADMIN.queryForList("""
                select s.principal_amount from pay.loan_schedule s join pay.loan l on l.id = s.loan_id
                 where l.tenant_id = ? and l.source = 'OPENING' order by s.installment_no""", BigDecimal.class, tenant))
                .usingElementComparator(BigDecimal::compareTo).containsExactly(new BigDecimal("1500000"),
                        new BigDecimal("1500000"), new BigDecimal("1000000"));
        assertThat(SimulationIT.in(admin, () -> loan.committedTotals(loanCtx, List.of())).getFirst().value())
                .isEqualByComparingTo("4000000");

        // the report: totals per month and code; March missing and the January SI difference
        String report = mvc.perform(get("/api/v1/payroll/opening-balances/report").with(as(admin))
                        .param("legalEntityId", le.toString()).param("goLiveMonth", GO_LIVE.toString()))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lockedSince").doesNotExist())
                .andExpect(jsonPath("$.issueCount").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat(new BigDecimal(JsonPath.<List<Object>>read(report,
                "$.totals[?(@.month=='2027-01' && @.code=='GROSS')].amount").getFirst().toString()))
                .isEqualByComparingTo("20000000");
        assertThat(new BigDecimal(JsonPath.<List<Object>>read(report, "$.totals[?(@.source=='LOAN')].amount")
                .getFirst().toString())).isEqualByComparingTo("4000000");
        assertThat(JsonPath.<List<String>>read(report, "$.employees[0].issues"))
                .containsExactlyInAnyOrder("MISSING_MONTH:2027-03", "SI_MISMATCH:2027-01:SI");
        mvc.perform(get("/api/v1/payroll/opening-balances/report").with(as(other))
                .param("legalEntityId", le.toString()).param("goLiveMonth", GO_LIVE.toString()))
                .andExpect(status().isNotFound());

        // sign-off: the open differences must be accepted with a note
        String signoff = """
                {"legalEntityId":"%s","goLiveMonth":"%s"%s}""";
        mvc.perform(post("/api/v1/payroll/opening-balances/sign-off").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(signoff.formatted(le, GO_LIVE, "")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("differences-open"));
        mvc.perform(post("/api/v1/payroll/opening-balances/sign-off").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(signoff.formatted(le, GO_LIVE,
                                ",\"acceptDifferences\":true,\"note\":\"Tháng 3 nhập sau, BHXH tháng 1 đã đối chiếu\"")))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signoff.issueCount").value(2))
                .andExpect(jsonPath("$.signoff.totalsSha256").value(JsonPath.<String>read(report, "$.totalsSha256")));
        mvc.perform(get("/api/v1/payroll/opening-balances/comparison-elements").with(as(admin))
                        .param("legalEntityId", le.toString())).andExpect(status().isOk())
                .andExpect(jsonPath("$.elements[?(@ == 'TOTAL.NET')]").isNotEmpty())
                .andExpect(jsonPath("$.elements[?(@ == 'LOAN_RECOVERY')]").isNotEmpty());

        // the first REGULAR run of the legal entity is approved: the opening balances are locked
        String g = mvc.perform(post("/api/v1/payroll/pay-groups").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"code":"OBG","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le)))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        mvc.perform(post("/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate").with(as(admin))
                .contentType(MediaType.APPLICATION_JSON).content("{}")).andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(GO_LIVE));
        String payload = "{\"format\":\"ob\"}";
        UUID snapshot = Ids.newId();
        ADMIN.update("""
                insert into pay.run_config_snapshot (tenant_id, id, config_sha256, legal_pack_id, legal_pack_version,
                       config_version, payload)
                values (?, ?, ?, ?, 1, 'it', cast(? as jsonb))""", tenant, snapshot,
                CanonicalJson.sha256Hex(payload + snapshot), Ids.newId(), payload);
        ADMIN.update("""
                insert into pay.payroll_run (tenant_id, id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, calc_mode, status, calc_phase, tax_month, config_snapshot_id,
                       legal_pack_id, legal_pack_version, override_version, config_version, code_version,
                       people_watermark, submitted_at, approved_at)
                values (?, ?, 'OB-2027-04', ?, ?, ?, '2027-04-01', 'REGULAR', 'FINAL', 'APPROVED', 'DONE',
                        '2027-04-01', ?, ?, 1, 0, 'it', 'it', now(), now(), now())""",
                tenant, Ids.newId(), group, period, le, snapshot, Ids.newId());

        assertThat(SimulationIT.in(admin, () -> ytd.validate(ctx, new ImportRow(3, "y3", null,
                ytd(no, "2027-03-01", "20000000", "800000", "440000", "17560000")))))
                .extracting(ImportType.RowMessage::code).containsExactly("opening-balance-locked");
        assertThat(SimulationIT.in(admin, () -> si.validate(siCtx, new ImportRow(2, "s2", null,
                SiLedgerIT.row(no, "2027-02-01", "SI", "CONTRIBUTE", "10000000", "8", "17", "800000", "1700000")))))
                .extracting(ImportType.RowMessage::code).contains("opening-balance-locked");
        Map<String, Object> l2 = new HashMap<>(l);
        l2.put("loan_no", "VAY-OB2-" + suffix);
        assertThat(SimulationIT.in(admin, () -> loan.validate(loanCtx, new ImportRow(2, "l2", null, l2))))
                .extracting(ImportType.RowMessage::code).containsExactly("opening-balance-locked");
        assertThat(SimulationIT.in(admin, () -> ytd.undoBlockers(ctx, List.of()))).isNotEmpty();
        assertThat(SimulationIT.in(admin, () -> loan.undoBlockers(loanCtx, List.of()))).isNotEmpty();
        assertThat(SimulationIT.in(admin, () -> si.undoBlockers(siCtx, List.of()))).isNotEmpty();
        mvc.perform(get("/api/v1/payroll/opening-balances/report").with(as(admin))
                        .param("legalEntityId", le.toString()).param("goLiveMonth", GO_LIVE.toString()))
                .andExpect(jsonPath("$.lockedSince").value("2027-04-01"));
        mvc.perform(post("/api/v1/payroll/opening-balances/sign-off").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content(signoff.formatted(le, GO_LIVE,
                                ",\"acceptDifferences\":true,\"note\":\"lại\"")))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("opening-balance-locked"));
    }
}
