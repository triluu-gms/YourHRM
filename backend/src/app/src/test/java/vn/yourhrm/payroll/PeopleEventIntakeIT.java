package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.peopleevents.ResultLineSources;
import vn.yourhrm.people.api.AdvanceDeductionRequested;
import vn.yourhrm.people.api.AppraisalFinalised;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.EmploymentEvents.InsuranceParticipationChanged;
import vn.yourhrm.people.api.ExpenseReimbursementApproved;
import vn.yourhrm.people.api.MaterialLiabilityDecided;
import vn.yourhrm.people.api.RewardApproved;
import vn.yourhrm.people.api.SalaryEvents.SalaryChanged;
import vn.yourhrm.people.api.SecondmentChanged;
import vn.yourhrm.people.api.TrainingRefundCancelled;
import vn.yourhrm.people.api.TrainingRefundRequested;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * BR-PAY-086 P2 / BR-PAY-094 (Dev4 pay-p2): People events applied to payroll through the inbox and the intake, once
 * per business source: a payable reward and an expense reimbursement become variable inputs of the open period
 * (paid by the simulation), a cash advance overdue becomes an ADVANCE deduction order (only with the employee's
 * consent), a training refund an OTHER order cancelled again by People, an appraisal a KPI quantity input only when the
 * tenant configures it; what cannot be applied waits (PENDING) or is put to review, then retried; the sources are
 * traceable for the result lines; the data scope hides other legal entities.
 */
class PeopleEventIntakeIT extends IntegrationTest {

    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    ResultLineSources sources;

    record World(UUID tenant, UUID le, UUID person, UUID employment, UUID group, UUID period, TestUser admin,
            TestUser other, TestUser owner) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        UUID role = FIX.role(tenant, "PAY_EVENTS", false, PayrollPermissions.PAYGROUP_VIEW,
                PayrollPermissions.PAYGROUP_UPDATE, PayrollPermissions.CALENDAR_PUBLISH,
                PayrollPermissions.SIMULATION_RUN, PayrollPermissions.COMPONENT_VIEW,
                PayrollPermissions.COMPONENT_UPDATE, PayrollPermissions.DEDUCTION_VIEW,
                PayrollPermissions.PEOPLE_EVENT_VIEW, PayrollPermissions.PEOPLE_EVENT_UPDATE);
        TestUser admin = FIX.user(tenant, "ev-admin-" + suffix + "@test.local");
        TestUser other = FIX.user(tenant, "ev-other-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(other, role, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);
        TestUser owner = FIX.owner(tenant);
        SimulationIT.law(tenant);

        String g = body(call(admin, "/api/v1/payroll/pay-groups", """
                {"code":"EV","nameVi":"Văn phòng","legalEntityId":"%s","payDay":5,
                 "payDayMonthOffset":1,"stdDayMethod":"FIXED_DAYS","stdDayValue":26}""".formatted(le))
                .andExpect(status().isCreated()));
        UUID group = UUID.fromString(JsonPath.read(g, "$.id"));
        call(admin, "/api/v1/payroll/pay-groups/" + group + "/calendars/2027/generate", "{}")
                .andExpect(status().isOk());
        UUID period = ADMIN.queryForObject("""
                select id from pay.pay_period where tenant_id = ? and pay_group_id = ? and period_start = ?""",
                UUID.class, tenant, group, java.sql.Date.valueOf(JAN1));
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, JAN1.minusYears(1), false,
                    "NEW", "E-" + suffix, "Phạm Văn Sự", JAN1.minusYears(1), null, null, "EMPLOYEE", null, null,
                    null, null, null, null, null, null, null, null, List.of()));
            for (String type : List.of("SI", "HI", "UI", "OA_OD")) {
                events.publishEvent(new InsuranceParticipationChanged(tenant, le, person, employment,
                        JAN1.minusYears(1), Ids.newId(), type, true, "FIRST_CONTRACT", null, false, null, null,
                        JAN1.minusYears(1), null, "ACTIVE", "HIRE"));
            }
            events.publishEvent(new SalaryChanged(tenant, le, person, employment, JAN1.minusYears(1), "HIRE",
                    Ids.newId(), null, "GROSS", "MONTHLY", new BigDecimal("20000000"), null, List.of(), null, "VND",
                    null, null, null, List.of(), "HIRE", null, JAN1.minusYears(1), null, null, null, null, null,
                    false, null, false));
            return null;
        });
        ADMIN.update("""
                insert into pay.pay_group_assignment (tenant_id, employment_id, pay_group_id, legal_entity_id,
                       valid_from, source)
                values (?, ?, ?, ?, '2026-01-01', 'RULE')""", tenant, employment, group, le);
        component(admin, "THUONG_NOI_BO", "EARNING", "MANUAL");
        component(admin, "HOAN_UNG_CP", "ALLOWANCE", "MANUAL");
        return new World(tenant, le, person, employment, group, period, admin, other, owner);
    }

    void component(TestUser admin, String code, String type, String method) throws Exception {
        UUID c = id(call(admin, "/api/v1/payroll/components", """
                {"code":"%s","nameVi":"Khoản %s","type":"%s"}""".formatted(code, code, type))
                .andExpect(status().isCreated()));
        UUID v = id(call(admin, "/api/v1/payroll/components/" + c + "/versions", """
                {"validFrom":"2026-01-01","calcMethod":"%s","payslipGroup":"THU_NHAP","displayOrder":10}"""
                .formatted(method)).andExpect(status().isCreated()));
        call(admin, "/api/v1/payroll/components/" + c + "/versions/" + v + "/activate",
                "{\"version\":0,\"closeOpenEnded\":false}").andExpect(status().isOk());
    }

    ResultActions call(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString();
    }

    static UUID id(ResultActions r) throws Exception {
        return UUID.fromString(JsonPath.read(body(r), "$.id"));
    }

    void publish(World w, Object event) throws Exception {
        SimulationIT.in(w.admin(), () -> {
            events.publishEvent(event);
            return null;
        });
    }

    Map<String, Object> intake(World w, String type, UUID source) {
        return ADMIN.queryForMap("""
                select id, status, action, applied_kind, applied_ref_id, pay_period_id, message
                  from pay.people_event_intake where tenant_id = ? and event_type = ? and source_ref_id = ?""",
                w.tenant(), type, source);
    }

    String simulate(World w) throws Exception {
        return body(call(w.admin(), "/api/v1/payroll/simulations", """
                {"employmentId":"%s","payPeriodId":"%s"}""".formatted(w.employment(), w.period()))
                .andExpect(status().isOk()));
    }

    @Test
    void rewardsAndExpensesBecomeInputsOncePerSource() throws Exception {
        World w = world("pay-ev-inputs");
        UUID reward = Ids.newId();
        RewardApproved r = new RewardApproved(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(9),
                reward, Ids.newId(), "QĐ-12/2027", "CASH", "COMPANY", new BigDecimal("2000000"), "VND", true, JAN1,
                "THUONG_NOI_BO", true);
        publish(w, r);
        publish(w, r); // redelivered: a duplicate in the inbox
        // the same reward published again with another decision: the intake dedupes the business fact
        publish(w, new RewardApproved(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(10), reward,
                Ids.newId(), "QĐ-12b/2027", "CASH", "COMPANY", new BigDecimal("2000000"), "VND", true, JAN1,
                "THUONG_NOI_BO", true));
        Map<String, Object> in = intake(w, "people.RewardApproved", reward);
        assertThat(in).containsEntry("status", "APPLIED").containsEntry("applied_kind", "VARIABLE_INPUT")
                .containsEntry("pay_period_id", w.period());
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.variable_input where tenant_id = ? and source_type = 'REWARD'
                   and source_ref_id = ? and status = 'ACTIVE'""", Integer.class, w.tenant(), reward)).isEqualTo(1);

        // a non-cash reward is recorded, not paid
        UUID title = Ids.newId();
        publish(w, new RewardApproved(w.tenant(), w.le(), w.person(), w.employment(), JAN1, title, Ids.newId(),
                "QĐ-13", "TITLE", "COMPANY", null, null, false, null, null, false));
        assertThat(intake(w, "people.RewardApproved", title)).containsEntry("status", "IGNORED");

        // an expense claim with an unknown component waits for review, nothing is created
        UUID claim = Ids.newId();
        publish(w, new ExpenseReimbursementApproved(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(14),
                claim, "CP-0001", null, "VND", new BigDecimal("1500000"), List.of(
                        new ExpenseReimbursementApproved.Item("HOAN_UNG_CP", false, new BigDecimal("1000000")),
                        new ExpenseReimbursementApproved.Item("CONG_TAC_PHI", true, new BigDecimal("500000")))));
        Map<String, Object> exp = intake(w, "people.ExpenseReimbursementApproved", claim);
        assertThat(exp).containsEntry("status", "NEEDS_REVIEW");
        assertThat((String) exp.get("message")).contains("CONG_TAC_PHI");
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.variable_input where tenant_id = ? and source_ref_id = ?""", Integer.class,
                w.tenant(), claim)).isZero();
        // C&B creates the component and retries: both lines become inputs
        component(w.admin(), "CONG_TAC_PHI", "ALLOWANCE", "MANUAL");
        call(w.admin(), "/api/v1/payroll/people-events/" + exp.get("id") + "/retry", "")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.intake.status").value("APPLIED"))
                .andExpect(jsonPath("$.inputs.length()").value(2));

        // the simulation pays them; the sources are traceable per component for the result lines
        String sim = simulate(w);
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.lines[?(@.code=='THUONG_NOI_BO')].amount"))
                .containsExactly(2000000);
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.lines[?(@.code=='CONG_TAC_PHI')].amount"))
                .containsExactly(500000);
        Map<UUID, Map<String, List<Map<String, Object>>>> traced = SimulationIT.in(w.admin(),
                () -> sources.sources(w.period(), JAN1, "REGULAR", List.of(w.employment())));
        assertThat(traced.get(w.employment()).get("THUONG_NOI_BO"))
                .containsExactly(Map.of("type", "REWARD", "id", reward.toString()));
        assertThat(traced.get(w.employment()).get("HOAN_UNG_CP"))
                .containsExactly(Map.of("type", "EXPENSE", "id", claim.toString()));

        // the list for C&B; another legal entity's user sees nothing of it
        mvc.perform(get("/api/v1/payroll/people-events").param("legalEntityId", w.le().toString())
                        .with(as(w.admin()))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
        mvc.perform(get("/api/v1/payroll/people-events/" + exp.get("id")).with(as(w.other())))
                .andExpect(status().isNotFound());
    }

    @Test
    void advancesAndTrainingRefundsBecomeDeductionOrders() throws Exception {
        World w = world("pay-ev-orders");
        // no consent: nothing is deducted, C&B reviews
        UUID adv = Ids.newId();
        publish(w, new AdvanceDeductionRequested(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(4),
                adv, "TU-0007", new BigDecimal("3000000"), "VND", "OVERDUE", null, null));
        assertThat(intake(w, "people.AdvanceDeductionRequested", adv)).containsEntry("status", "NEEDS_REVIEW");
        UUID adv2 = Ids.newId();
        publish(w, new AdvanceDeductionRequested(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(4),
                adv2, "TU-0008", new BigDecimal("3000000"), "VND", "OVERDUE", "CONSENT-1", Instant.now()));
        Map<String, Object> a = intake(w, "people.AdvanceDeductionRequested", adv2);
        assertThat(a).containsEntry("status", "APPLIED").containsEntry("applied_kind", "DEDUCTION_ORDER");
        Map<String, Object> order = ADMIN.queryForMap("""
                select o.order_type, o.amount, o.total_amount, o.from_month, o.source_type, o.source_ref_id, c.code
                  from pay.deduction_order o join pay.salary_component c on c.id = o.component_id
                 where o.id = ?""", a.get("applied_ref_id"));
        assertThat(order).containsEntry("order_type", "ADVANCE").containsEntry("code", "ADVANCE_RECOVERY")
                .containsEntry("source_type", "people.AdvanceDeductionRequested").containsEntry("source_ref_id", adv2);
        assertThat((BigDecimal) order.get("total_amount")).isEqualByComparingTo("3000000");

        // training refund on termination: an OTHER order; cancelled by People before anything was recovered
        UUID bond = Ids.newId();
        UUID separation = Ids.newId();
        publish(w, new TrainingRefundRequested(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(30),
                bond, separation, new BigDecimal("4500000"), "VND", "PRO_RATA", LocalDate.of(2026, 1, 1),
                LocalDate.of(2028, 1, 1)));
        Map<String, Object> t = intake(w, "people.TrainingRefundRequested", bond);
        assertThat(t).containsEntry("status", "APPLIED");
        assertThat(ADMIN.queryForMap("""
                select o.order_type, c.code, o.status from pay.deduction_order o
                  join pay.salary_component c on c.id = o.component_id where o.id = ?""", t.get("applied_ref_id")))
                .containsEntry("order_type", "OTHER").containsEntry("code", "TRAINING_REFUND")
                .containsEntry("status", "ACTIVE");

        // the simulation of January recovers the advance and the refund
        String sim = simulate(w);
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.lines[?(@.code=='ADVANCE_RECOVERY')].amount"))
                .containsExactly(3000000);
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.lines[?(@.code=='TRAINING_REFUND')].amount"))
                .containsExactly(4500000);

        publish(w, new TrainingRefundCancelled(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(30),
                bond, separation, "TERMINATION_CANCELLED"));
        assertThat(ADMIN.queryForObject("select status from pay.deduction_order where id = ?", String.class,
                t.get("applied_ref_id"))).isEqualTo("CANCELLED");
        assertThat(intake(w, "people.TrainingRefundRequested", bond)).containsEntry("status", "CANCELLED");
        assertThat(intake(w, "people.TrainingRefundCancelled", bond)).containsEntry("status", "APPLIED");
    }

    Map<String, Object> liabilityIntake(World w, UUID liability, String status) {
        return ADMIN.queryForMap("""
                select id, status, applied_kind, applied_ref_id, message from pay.people_event_intake
                 where tenant_id = ? and event_type = 'people.MaterialLiabilityDecided' and source_key = ?""",
                w.tenant(), liability + ":" + status);
    }

    MaterialLiabilityDecided liability(World w, UUID id, String total, String currency, String monthly,
            String status) {
        return new MaterialLiabilityDecided(w.tenant(), w.le(), w.person(), w.employment(), JAN1.minusDays(5), id,
                Ids.newId(), "QĐ-BT-01/2027", new BigDecimal(total), currency,
                monthly == null ? null : new BigDecimal(monthly), JAN1, 2, status);
    }

    /** PAY-P2C-09: material liabilities become DAMAGE_COMPENSATION orders capped at 30 %, cancelled again by People. */
    @Test
    void materialLiabilitiesBecomeCappedDamageOrders() throws Exception {
        World w = world("pay-ev-liability");
        TestLegalParameters.define(w.tenant(), "DEDUCTION.DAMAGE_COMPENSATION.CAP_PCT", new BigDecimal("30"));
        UUID first = Ids.newId();
        publish(w, liability(w, first, "12000000", "VND", "8000000", "APPROVED"));
        publish(w, liability(w, first, "12000000", "VND", "8000000", "APPROVED")); // redelivered
        Map<String, Object> in = liabilityIntake(w, first, "APPROVED");
        assertThat(in).containsEntry("status", "APPLIED").containsEntry("applied_kind", "DEDUCTION_ORDER");
        Map<String, Object> order = ADMIN.queryForMap("""
                select o.order_type, o.amount, o.total_amount, o.cap_pct, o.from_month::text as from_month, o.source_type,
                       o.source_ref_id, o.reference_no, o.status, c.code
                  from pay.deduction_order o join pay.salary_component c on c.id = o.component_id
                 where o.id = ?""", in.get("applied_ref_id"));
        assertThat(order).containsEntry("order_type", "DAMAGE_COMPENSATION").containsEntry("code", "DAMAGE_COMPENSATION")
                .containsEntry("from_month", "2027-01-01").containsEntry("source_type", "people.MaterialLiabilityDecided")
                .containsEntry("source_ref_id", first).containsEntry("reference_no", "QĐ-BT-01/2027")
                .containsEntry("status", "ACTIVE");
        assertThat((BigDecimal) order.get("amount")).isEqualByComparingTo("8000000");
        assertThat((BigDecimal) order.get("total_amount")).isEqualByComparingTo("12000000");
        assertThat((BigDecimal) order.get("cap_pct")).isEqualByComparingTo("30");
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.deduction_order where tenant_id = ? and source_ref_id = ?""", Integer.class,
                w.tenant(), first)).isEqualTo(1);

        // January: 8,000,000 due, 30 % x 17,460,000 = 5,238,000 taken, the rest carried
        String sim = simulate(w);
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.lines[?(@.code=='DAMAGE_COMPENSATION')].amount"))
                .containsExactly(5238000);
        assertThat(JsonPath.<List<Object>>read(sim, "$.result.recoveries[?(@.orderType=='DAMAGE_COMPENSATION')].reason"))
                .containsExactly("CAP");

        // cancelled before anything was recovered: the order is cancelled
        publish(w, liability(w, first, "12000000", "VND", "8000000", "CANCELLED"));
        assertThat(ADMIN.queryForObject("select status from pay.deduction_order where id = ?", String.class,
                in.get("applied_ref_id"))).isEqualTo("CANCELLED");
        assertThat(liabilityIntake(w, first, "APPROVED")).containsEntry("status", "CANCELLED");
        assertThat(liabilityIntake(w, first, "CANCELLED")).containsEntry("status", "APPLIED");

        // cancelled after an approved run recovered part of it: the order is ended, C&B reviews a refund
        UUID second = Ids.newId();
        publish(w, liability(w, second, "6000000", "VND", null, "APPROVED"));
        UUID secondOrder = (UUID) liabilityIntake(w, second, "APPROVED").get("applied_ref_id");
        ADMIN.update("update pay.deduction_order set recovered_amount = 1000000 where id = ?", secondOrder);
        publish(w, liability(w, second, "6000000", "VND", null, "CANCELLED"));
        assertThat(ADMIN.queryForObject("select status from pay.deduction_order where id = ?", String.class,
                secondOrder)).isEqualTo("COMPLETED");
        assertThat(liabilityIntake(w, second, "CANCELLED")).containsEntry("status", "NEEDS_REVIEW");

        // a foreign currency is not converted: C&B reviews, no order
        UUID third = Ids.newId();
        publish(w, liability(w, third, "500", "USD", "100", "APPROVED"));
        assertThat(liabilityIntake(w, third, "APPROVED")).containsEntry("status", "NEEDS_REVIEW");
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.deduction_order where tenant_id = ? and source_ref_id = ?""", Integer.class,
                w.tenant(), third)).isZero();
    }

    @Test
    void appraisalsOnlyWhenConfiguredAndPendingWithoutPeriod() throws Exception {
        World w = world("pay-ev-kpi");
        component(w.admin(), "KPI_SCORE", "INFORMATION", "MANUAL");
        UUID first = Ids.newId();
        publish(w, new AppraisalFinalised(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(30), first,
                Ids.newId(), "KPI-01-2027", "MONTHLY_KPI", JAN1, JAN1.plusDays(30), new BigDecimal("4"),
                new BigDecimal("5"), "A", null));
        assertThat(intake(w, "people.AppraisalFinalised", first)).containsEntry("status", "IGNORED");

        mvc.perform(put("/api/v1/core/settings/pay.people_event_rules").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"level":"TENANT","value":{"appraisal":{"componentCode":"KPI_SCORE",
                                 "value":"PERCENT"}}}"""))
                .andExpect(status().isOk());
        UUID second = Ids.newId();
        publish(w, new AppraisalFinalised(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusDays(30), second,
                Ids.newId(), "KPI-01-2027", "MONTHLY_KPI", JAN1, JAN1.plusDays(30), new BigDecimal("4"),
                new BigDecimal("5"), "A", null));
        assertThat(intake(w, "people.AppraisalFinalised", second)).containsEntry("status", "APPLIED");
        assertThat(ADMIN.queryForObject("""
                select qty from pay.variable_input where tenant_id = ? and source_type = 'KPI' and source_ref_id = ?""",
                BigDecimal.class, w.tenant(), second)).isEqualByComparingTo("80");

        // a reward for a month without a calendar waits for its period
        UUID later = Ids.newId();
        publish(w, new RewardApproved(w.tenant(), w.le(), w.person(), w.employment(), LocalDate.of(2028, 6, 1),
                later, Ids.newId(), "QĐ-99", "CASH", "COMPANY", new BigDecimal("1000000"), "VND", true,
                LocalDate.of(2028, 6, 1), "THUONG_NOI_BO", true));
        Map<String, Object> pending = intake(w, "people.RewardApproved", later);
        assertThat(pending).containsEntry("status", "PENDING");
        call(w.admin(), "/api/v1/payroll/people-events/retry-pending", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.applied").value(0));
        call(w.admin(), "/api/v1/payroll/people-events/" + pending.get("id") + "/ignore", "{\"reason\":\"\"}")
                .andExpect(status().isUnprocessableContent());
        call(w.admin(), "/api/v1/payroll/people-events/" + pending.get("id") + "/ignore",
                "{\"reason\":\"Chi ngoài lương\"}").andExpect(status().isOk())
                .andExpect(jsonPath("$.intake.status").value("IGNORED"));
    }

    @Test
    void secondmentsAreRecordedForReviewOncePerStatus() throws Exception {
        World w = world("pay-ev-secondment");
        UUID line = Ids.newId();
        UUID host = Ids.newId();
        SecondmentChanged started = new SecondmentChanged(w.tenant(), w.le(), w.person(), w.employment(),
                JAN1.plusDays(14), "STARTED", Ids.newId(), line, host, host, true, JAN1.plusDays(14),
                JAN1.plusMonths(3), null, null, null, null, false, null);
        publish(w, started);
        publish(w, started); // redelivered
        Map<String, Object> i = ADMIN.queryForMap("""
                select id, status, action, details::text as details from pay.people_event_intake
                 where tenant_id = ? and event_type = 'people.SecondmentChanged' and source_ref_id = ?""",
                w.tenant(), line);
        assertThat(i).containsEntry("status", "NEEDS_REVIEW").containsEntry("action", "SECONDMENT");
        assertThat((String) i.get("details")).contains("\"payBy\": \"HOST\"").contains("\"costRecharge\": true");
        publish(w, new SecondmentChanged(w.tenant(), w.le(), w.person(), w.employment(), JAN1.plusMonths(3)
                .plusDays(1), "ENDED", Ids.newId(), line, host, w.le(), false, JAN1.plusDays(14), JAN1.plusMonths(3),
                null, null, null, null, false, null));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.people_event_intake
                 where tenant_id = ? and event_type = 'people.SecondmentChanged' and source_ref_id = ?""",
                Long.class, w.tenant(), line)).isEqualTo(2L);
    }
}
