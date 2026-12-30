package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.people.api.BusinessTripFeed;
import vn.yourhrm.people.api.BusinessTripFeed.TripChange;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Expenses and cash advances (BR-PPL-110..113, process P10): expense types with the reimbursement route and policy
 * limits, the T&amp;A business-trip projection with the claim prefill, ESS cash advance and claim approved by the line
 * manager, the policy check on submit, settlement of the advance, {@code people.ExpenseReimbursementApproved} for
 * payroll-routed lines, the finance export file, and {@code people.AdvanceDeductionRequested} for overdue advances
 * (consent required) and at termination.
 */
class ExpenseIT extends SeparationTestBase {

    static final String BASE = "/api/v1/people";
    static final LocalDate TODAY = LocalDate.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));

    @Autowired
    vn.yourhrm.people.internal.application.PeopleDailyJob dailyJob;

    @Autowired
    BusinessTripFeed feed;

    record Setup(World w, TestUser me, UUID perDiem, UUID hotel) {
    }

    ResultActions putJson(TestUser user, String path, String json) throws Exception {
        return mvc.perform(put(path).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(json))
                .andDo(FAIL_ON_500);
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    static int ver(String table, UUID id) {
        return ADMIN.queryForObject("select version from hr." + table + " where id = ?", Integer.class, id);
    }

    /** A Payroll component with an ACTIVE version from 2020 (PAY-P2C-07 checks expense types against it). */
    static void payComponent(UUID tenant, String code, String type) {
        UUID id = ADMIN.queryForObject("""
                insert into pay.salary_component (tenant_id, code, name, component_type)
                values (?, ?, ?, ?) returning id""", UUID.class, tenant, code, code, type);
        ADMIN.update("""
                insert into pay.component_version (tenant_id, component_id, valid_from, calc_method, status)
                values (?, ?, '2020-01-01', 'MANUAL', 'ACTIVE')""", tenant, id);
    }

    Setup setup(String slug) throws Exception {
        World w = world(slug);
        TestUser me = PPL.userWith(w.tenant(), "SELF", List.of(), PeoplePermissions.ESS_VIEW,
                PeoplePermissions.ESS_REQUEST);
        PPL.link(me, w.emp());
        ADMIN.update("update core.org_unit_version set manager_user_id = ? where org_unit_id = ?",
                w.approver().userId(), w.unit().id());
        postJson(w.hr(), BASE + "/expense-types", "{\"code\":\"PD\",\"name\":\"x\",\"reimbursementRoute\":\"PAYROLL\"}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("pay-component-required"));
        // PAY-P2C-07: the code must be an active EARNING component in Payroll, not a deduction nor an unknown code
        payComponent(w.tenant(), "EXP_PERDIEM", "EARNING");
        payComponent(w.tenant(), "KT_DAMAGE", "DEDUCTION");
        for (String code : List.of("NO_SUCH_CODE", "KT_DAMAGE")) {
            postJson(w.hr(), BASE + "/expense-types", """
                    {"code":"PD","name":"x","reimbursementRoute":"PAYROLL","payComponentCode":"%s"}""".formatted(code))
                    .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("unknown-pay-component"));
        }
        UUID perDiem = id(postJson(w.hr(), BASE + "/expense-types", """
                {"code":"PER_DIEM","name":"Phụ cấp công tác","category":"PER_DIEM","receiptRequired":false,
                 "reimbursementRoute":"PAYROLL","payComponentCode":"exp_perdiem","taxable":false,
                 "businessTripRequired":true}""").andExpect(status().isCreated())
                .andExpect(jsonPath("$.payComponentCode").value("EXP_PERDIEM")));
        UUID hotel = id(postJson(w.hr(), BASE + "/expense-types", """
                {"code":"HOTEL","name":"Khách sạn","category":"ACCOMMODATION","vatInvoiceRequired":true,
                 "glAccountCode":"6427"}""").andExpect(status().isCreated())
                .andExpect(jsonPath("$.reimbursementRoute").value("FINANCE_EXPORT")));
        postJson(w.hr(), BASE + "/expense-limits", """
                {"expenseTypeId":"%s","basis":"PER_DAY","limitAmount":300000,"validFrom":"2026-01-01"}"""
                .formatted(perDiem)).andExpect(status().isCreated());
        postJson(w.hr(), BASE + "/expense-limits", """
                {"expenseTypeId":"%s","basis":"PER_DAY","tripScope":"OVERSEAS","limitAmount":1000000,
                 "validFrom":"2026-01-01"}""".formatted(perDiem)).andExpect(status().isCreated());
        postJson(w.hr(), BASE + "/expense-limits", """
                {"expenseTypeId":"%s","basis":"PER_ITEM","limitAmount":2000000,"enforcement":"BLOCK",
                 "validFrom":"2026-01-01"}""".formatted(hotel)).andExpect(status().isCreated());
        return new Setup(w, me, perDiem, hotel);
    }

    UUID trip(Setup s, LocalDate start) throws Exception {
        UUID trip = Ids.newId();
        UUID event = Ids.newId();
        TripChange change = new TripChange(trip, s.w().emp().employmentId(), s.w().le(), start, start.plusDays(2),
                "FULL", "FULL", "Đà Nẵng", false, "VN", null, "APPROVED");
        assertThat(in(s.w().hr(), () -> feed.businessTripChanged(event, change))).isEqualTo(Outcome.PROCESSED);
        assertThat(in(s.w().hr(), () -> feed.businessTripChanged(event, change))).isEqualTo(Outcome.DUPLICATE);
        return trip;
    }

    /** An ESS advance, approved by the line manager and paid by finance. */
    UUID paidAdvance(Setup s, String amount, UUID trip, boolean consent) throws Exception {
        UUID adv = id(postJson(s.me(), BASE + "/me/cash-advances", """
                {"purpose":"Công tác Đà Nẵng","amount":%s,%s"settleByDate":"%s","deductionConsent":%s}"""
                .formatted(amount, trip == null ? "" : "\"businessTripId\":\"" + trip + "\",", TODAY.plusDays(10),
                        consent))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.status").value("DRAFT")));
        postJson(s.me(), BASE + "/me/cash-advances/" + adv + "/submit", "{\"version\":" + ver("cash_advance", adv) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUBMITTED"));
        decide(s.w().approver(), adv, "APPROVE");
        postJson(s.w().hr(), BASE + "/cash-advances/" + adv + "/pay", """
                {"paidDate":"%s","reference":"PC-01","version":%d}""".formatted(TODAY, ver("cash_advance", adv)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("PAID"))
                .andExpect(jsonPath("$.openAmount").value(new BigDecimal(amount).intValue()));
        return adv;
    }

    // ---------------------------------------------------------------------------------------------------------------

    @Test
    void aTripClaimSettlesTheAdvanceAndRoutesTheBalanceToPayrollAndTheFinanceFile() throws Exception {
        Setup s = setup("exp-claim");
        World w = s.w();
        LocalDate start = TODAY.minusDays(20);
        UUID trip = trip(s, start);
        mvc.perform(get(BASE + "/me/business-trips").with(as(s.me()))).andExpect(jsonPath("$[0].days").value(3));
        mvc.perform(get(BASE + "/me/business-trips/" + trip + "/expense-prefill").with(as(s.me())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.suggestions[0].expenseTypeCode").value("PER_DIEM"))
                .andExpect(jsonPath("$.suggestions[0].amount").value(900000));
        UUID adv = paidAdvance(s, "1000000", trip, false);

        // a claim without the trip cannot hold a per-diem line
        String perDiemLine = """
                {"expenseTypeId":"%s","expenseDate":"%s","quantity":3,"amount":1000000%s}""";
        String hotelLine = """
                {"expenseTypeId":"%s","expenseDate":"%s","amount":%s,"receiptDocumentId":"%s"%s}""";
        String invoice = ",\"invoiceNo\":\"00001234\",\"invoiceSeries\":\"1C26TAA\",\"invoiceDate\":\"" + start
                + "\",\"sellerTaxCode\":\"0101234567\",\"sellerName\":\"Khách sạn Biển\"";
        UUID doc = Ids.newId();
        UUID noTrip = id(postJson(s.me(), BASE + "/me/expense-claims", """
                {"title":"x","lines":[%s]}""".formatted(perDiemLine.formatted(s.perDiem(), start, "")))
                .andExpect(status().isCreated()));
        postJson(s.me(), BASE + "/me/expense-claims/" + noTrip + "/submit",
                "{\"version\":" + ver("expense_claim", noTrip) + "}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("business-trip-required"));

        // the trip claim: hotel first, then the per diem; checked line by line on submit
        UUID claim = id(postJson(s.me(), BASE + "/me/expense-claims", """
                {"title":"Công tác Đà Nẵng","businessTripId":"%s","cashAdvanceId":"%s","lines":[%s,%s]}"""
                .formatted(trip, adv, hotelLine.formatted(s.hotel(), start, "2500000", doc, ""),
                        perDiemLine.formatted(s.perDiem(), start.plusDays(1), "")))
                .andExpect(status().isCreated()).andExpect(jsonPath("$.totalAmount").value(3500000))
                .andExpect(jsonPath("$.lines.length()").value(2)));
        String submit = "{\"version\":%d}";
        postJson(s.me(), BASE + "/me/expense-claims/" + claim + "/submit", submit.formatted(ver("expense_claim", claim)))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("vat-invoice-required"));
        String update = """
                {"version":%d,"title":"Công tác Đà Nẵng","businessTripId":"%s","cashAdvanceId":"%s","lines":[%s,%s]}""";
        putJson(s.me(), BASE + "/me/expense-claims/" + claim, update.formatted(ver("expense_claim", claim), trip, adv,
                hotelLine.formatted(s.hotel(), start, "2500000", doc, invoice),
                perDiemLine.formatted(s.perDiem(), start.plusDays(1), ""))).andExpect(status().isOk());
        postJson(s.me(), BASE + "/me/expense-claims/" + claim + "/submit", submit.formatted(ver("expense_claim", claim)))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("over-limit"));
        putJson(s.me(), BASE + "/me/expense-claims/" + claim, update.formatted(ver("expense_claim", claim), trip, adv,
                hotelLine.formatted(s.hotel(), start, "1800000", doc, invoice),
                perDiemLine.formatted(s.perDiem(), start.plusDays(1), ""))).andExpect(status().isOk());
        postJson(s.me(), BASE + "/me/expense-claims/" + claim + "/submit", submit.formatted(ver("expense_claim", claim)))
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("over-limit-reason-required"));
        putJson(s.me(), BASE + "/me/expense-claims/" + claim, update.formatted(ver("expense_claim", claim), trip, adv,
                hotelLine.formatted(s.hotel(), start, "1800000", doc, invoice),
                perDiemLine.formatted(s.perDiem(), start.plusDays(1), ",\"overLimitReason\":\"Thêm buổi tối\"")))
                .andExpect(status().isOk());
        postJson(s.me(), BASE + "/me/expense-claims/" + claim + "/submit", submit.formatted(ver("expense_claim", claim)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SUBMITTED"))
                .andExpect(jsonPath("$.advanceOffsetAmount").value(1000000))
                .andExpect(jsonPath("$.payableAmount").value(1800000))
                .andExpect(jsonPath("$.lines[1].overLimit").value(true))
                .andExpect(jsonPath("$.lines[1].limitAmount").value(900000));

        // approval: the advance is settled by the hotel line; per diem → payroll, rest of the hotel → finance file
        decide(w.approver(), claim, "APPROVE");
        mvc.perform(get(BASE + "/expense-claims/" + claim).with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("APPROVED"))
                .andExpect(jsonPath("$.lines[0].offsetAmount").value(1000000))
                .andExpect(jsonPath("$.lines[0].reimbursementStatus").value("PENDING"))
                .andExpect(jsonPath("$.lines[1].reimbursementStatus").value("SENT_TO_PAYROLL"));
        assertThat(ADMIN.queryForObject("select status from hr.cash_advance where id = ?", String.class, adv))
                .isEqualTo("SETTLED");
        List<Map<String, Object>> sent = events(w.tenant(), "people.ExpenseReimbursementApproved");
        assertThat(sent).hasSize(1);
        assertThat((String) sent.getFirst().get("payload")).contains("\"payComponentCode\":\"EXP_PERDIEM\"")
                .contains("\"totalAmount\":1000000").contains("\"taxable\":false")
                .doesNotContain("Khách sạn").doesNotContain("0101234567");

        // finance export of the hotel balance
        mvc.perform(get(BASE + "/expense-exports/pending").with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].reimbursedAmount").value(800000));
        UUID batch = id(postJson(w.hr(), BASE + "/expense-exports", "{\"legalEntityId\":\"" + w.le() + "\"}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.lineCount").value(1))
                .andExpect(jsonPath("$.totalAmount").value(800000)));
        mvc.perform(get(BASE + "/expense-exports/" + batch + "/file").with(as(w.hr()))).andExpect(status().isOk())
                .andExpect(content().contentTypeCompatibleWith("text/csv"))
                .andExpect(content().string(Matchers.containsString("0101234567")))
                .andExpect(content().string(Matchers.containsString("6427")));
        postJson(w.hr(), BASE + "/expense-exports", "{}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("nothing-to-export"));

        // a cancelled trip can no longer be claimed
        UUID cancelEvent = Ids.newId();
        assertThat(in(w.hr(), () -> feed.businessTripChanged(cancelEvent, new TripChange(trip, null, null, null, null,
                null, null, null, false, null, null, "CANCELLED")))).isEqualTo(Outcome.PROCESSED);
        postJson(s.me(), BASE + "/me/expense-claims", "{\"title\":\"x\",\"businessTripId\":\"" + trip + "\"}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("invalid-business-trip"));
    }

    @Test
    void anOverdueAdvanceIsSentToPayrollOnlyWithTheEmployeesConsent() throws Exception {
        Setup s = setup("exp-overdue");
        World w = s.w();
        UUID without = paidAdvance(s, "1000000", null, false);
        UUID with = paidAdvance(s, "600000", null, true);
        ADMIN.update("update hr.cash_advance set settle_by_date = ? where id in (?, ?)",
                java.sql.Date.valueOf(TODAY.minusDays(1)), without, with);
        mvc.perform(get(BASE + "/cash-advances").param("overdue", "true").with(as(w.hr())))
                .andExpect(jsonPath("$.length()").value(2)).andExpect(jsonPath("$[0].overdue").value(true));
        postJson(w.hr(), BASE + "/cash-advances/" + without + "/request-deduction",
                "{\"version\":" + ver("cash_advance", without) + "}")
                .andExpect(status().is(422)).andExpect(jsonPath("$.code").value("deduction-consent-missing"));
        postJson(w.hr(), BASE + "/cash-advances/overdue/request-deductions", "{}").andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].status").value("DEDUCTION_REQUESTED"))
                .andExpect(jsonPath("$[0].deductionReason").value("OVERDUE"));
        List<Map<String, Object>> deductions = events(w.tenant(), "people.AdvanceDeductionRequested");
        assertThat(deductions).hasSize(1);
        assertThat((String) deductions.getFirst().get("payload")).contains("\"amount\":600000")
                .contains("\"reason\":\"OVERDUE\"").contains("\"consentRef\":\"hr.cash_advance:" + with);

        // the other one is settled with the employee: cash returned
        postJson(w.hr(), BASE + "/cash-advances/" + without + "/return",
                "{\"amount\":1500000,\"version\":" + ver("cash_advance", without) + "}")
                .andExpect(status().is(422));
        postJson(w.hr(), BASE + "/cash-advances/" + without + "/return",
                "{\"amount\":1000000,\"version\":" + ver("cash_advance", without) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("SETTLED"));
        mvc.perform(get(BASE + "/me/cash-advances").with(as(s.me()))).andExpect(jsonPath("$.length()").value(2));
    }

    @Test
    void theDailyJobSendsOverdueAdvancesWithConsentToPayroll() throws Exception {
        Setup s = setup("exp-overdue-job");
        World w = s.w();
        UUID without = paidAdvance(s, "1000000", null, false);
        UUID with = paidAdvance(s, "600000", null, true);
        ADMIN.update("update hr.cash_advance set settle_by_date = ? where id in (?, ?)",
                java.sql.Date.valueOf(TODAY.minusDays(1)), without, with);
        for (int run = 0; run < 2; run++) {   // idempotent
            vn.yourhrm.shared.common.tenancy.TenantContext.callWith(
                    new vn.yourhrm.shared.common.tenancy.TenantContext(w.tenant(), null, "test-job", null, null),
                    () -> dailyJob.runDaily(TODAY));
        }
        assertThat(ADMIN.queryForObject("select status || ':' || deduction_reason from hr.cash_advance where id = ?",
                String.class, with)).isEqualTo("DEDUCTION_REQUESTED:OVERDUE");
        assertThat(ADMIN.queryForObject("select status from hr.cash_advance where id = ?", String.class, without))
                .isEqualTo("PAID");
        assertThat(events(w.tenant(), "people.AdvanceDeductionRequested")).hasSize(1);
    }

    @Test
    void anOpenAdvanceIsDeductedInTheFinalSettlementWhenTheTerminationIsScheduled() throws Exception {
        Setup s = setup("exp-leaver");
        UUID adv = paidAdvance(s, "750000", null, true);
        scheduled(s.w(), attrs("EMPLOYEE_RESIGNATION", "2026-01-10", "2026-03-01", null));
        assertThat(ADMIN.queryForMap("select status, deduction_reason, deduction_amount from hr.cash_advance where id = ?",
                adv)).containsEntry("status", "DEDUCTION_REQUESTED").containsEntry("deduction_reason", "TERMINATION");
        assertThat(events(s.w().tenant(), "people.AdvanceDeductionRequested")).singleElement()
                .satisfies(e -> assertThat((String) e.get("payload")).contains("\"reason\":\"TERMINATION\"")
                        .contains("\"effectiveDate\":\"2026-03-01\""));
    }
}
