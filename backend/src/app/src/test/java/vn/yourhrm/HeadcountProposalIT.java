package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.recruitment.api.StaffingPlanApproved;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * CORE-P2-08 (D-core-06, C-25): an approved staffing plan ({@code rec.StaffingPlanApproved}, the real Recruitment
 * record serialised as the outbox does) becomes a headcount change proposal; nothing is applied until an admin applies
 * it, which overwrites the position FTE budgets (absolute values) from the plan period start. Replays are no-ops; a
 * newer plan version supersedes a pending proposal; a dismissal needs a reason.
 */
class HeadcountProposalIT extends IntegrationTest {

    static final LocalDate START = LocalDate.of(2026, 1, 1);
    static final LocalDate PERIOD = LocalDate.of(2027, 1, 1);

    @Autowired
    List<BusConsumer> consumers;

    @Autowired
    JsonMapper json;

    record World(UUID tenant, TestUser owner, UUID le, OrgUnit unit, UUID jobTitle) {
    }

    static World world(String name) {
        UUID tenant = FIX.tenant(name);
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit root = FIX.orgUnit(tenant, "ROOT", null, le, null, START, null);
        UUID job = Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'STAFF', 'Nhân viên')",
                tenant, job);
        return new World(tenant, owner, le, root, job);
    }

    UUID position(World w, String code, int fte) throws Exception {
        String body = mvc.perform(post("/api/v1/core/positions").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"code\":\"" + code + "\",\"validFrom\":\"" + START + "\",\"attributes\":{\"jobTitleId\":\""
                                + w.jobTitle() + "\",\"orgUnitId\":\"" + w.unit().id() + "\",\"fteBudget\":" + fte
                                + ",\"status\":\"ACTIVE\"}}"))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    void deliver(World w, UUID eventId, StaffingPlanApproved plan) throws Exception {
        BusEvent e = new BusEvent(eventId, StaffingPlanApproved.TYPE, 1, "rec", w.tenant(), w.le(),
                "rec.staffing_plan", plan.planId(), Instant.now(), plan.periodStart(), null, false, false,
                json.writeValueAsString(plan));
        BusConsumer consumer = consumers.stream().filter(c -> c.name().equals("core.StaffingPlanHeadcount"))
                .findFirst().orElseThrow();
        TenantContext.callWith(new TenantContext(w.tenant(), null, "bus", "t", null), () -> {
            consumer.handle(e);
            return null;
        });
    }

    StaffingPlanApproved plan(World w, UUID planId, int version, UUID superseded, UUID p1, int fte1, UUID p2) {
        return new StaffingPlanApproved(w.tenant(), planId, w.le(), "FY2027", version, superseded, PERIOD,
                PERIOD.plusYears(1).minusDays(1), List.of(
                        new StaffingPlanApproved.Line(Ids.newId(), w.unit().id(), p1, null, w.jobTitle(), null, fte1,
                                BigDecimal.valueOf(fte1)),
                        new StaffingPlanApproved.Line(Ids.newId(), w.unit().id(), p2, null, w.jobTitle(), null, 2,
                                new BigDecimal("2.00")),
                        new StaffingPlanApproved.Line(Ids.newId(), w.unit().id(), null, "NEW-ANALYST", w.jobTitle(),
                                null, 1, BigDecimal.ONE)));
    }

    static int version(UUID proposal) {
        return ADMIN.queryForObject("select version from core.headcount_proposal where id = ?", Integer.class, proposal);
    }

    ResultActions postJson(TestUser user, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static BigDecimal fte(UUID position, LocalDate on) {
        return ADMIN.queryForObject("""
                select fte_budget from core.position_version where position_id = ? and valid_during @> cast(? as date)""",
                BigDecimal.class, position, on);
    }

    /** The single {@code core.HeadcountProposalResolved} outbox payload of a proposal (CORE-P2-33). */
    static String resolvedPayload(UUID proposal) {
        List<String> payloads = ADMIN.queryForList("""
                select payload::text from core.outbox_event
                 where event_type = 'core.HeadcountProposalResolved' and aggregate_type = 'core.headcount_proposal'
                   and aggregate_id = ?""", String.class, proposal);
        assertThat(payloads).hasSize(1);
        return payloads.getFirst();
    }

    static List<String> outcomes(String payload, String path) {
        return JsonPath.read(payload, path + ".outcome");
    }

    @Test
    @SuppressWarnings("unchecked")
    void anApprovedPlanBecomesAProposalThatAnAdminAppliesOrDismisses() throws Exception {
        World w = world("hc-proposal");
        UUID p1 = position(w, "P1", 1);
        UUID p2 = position(w, "P2", 2);
        UUID planId = Ids.newId();
        StaffingPlanApproved v1 = plan(w, planId, 1, null, p1, 3, p2);

        // replay-safe: the same event twice, and the same plan version in another event
        UUID eventId = Ids.newId();
        deliver(w, eventId, v1);
        deliver(w, eventId, v1);
        deliver(w, Ids.newId(), v1);
        assertThat(ADMIN.queryForObject("select count(*) from core.headcount_proposal where tenant_id = ?",
                Integer.class, w.tenant())).isOne();
        // nothing applied automatically
        assertThat(fte(p1, PERIOD)).isEqualByComparingTo("1");
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'core.HeadcountProposalReceived'""",
                Integer.class, w.tenant())).isPositive();

        String list = mvc.perform(get("/api/v1/core/headcount-proposals?status=PENDING").with(as(w.owner())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].planCode").value("FY2027"))
                .andExpect(jsonPath("$[0].effectiveDate").value(PERIOD.toString()))
                .andExpect(jsonPath("$[0].changeCount").value(1))
                .andReturn().getResponse().getContentAsString();
        UUID proposal = UUID.fromString(JsonPath.read(list, "$[0].id"));
        mvc.perform(get("/api/v1/core/headcount-proposals/" + proposal).with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.lines.length()").value(3))
                .andExpect(jsonPath("$.lines[?(@.positionCode == 'P1')].status").value(org.hamcrest.Matchers
                        .contains("PENDING")))
                .andExpect(jsonPath("$.lines[?(@.positionCode == 'P2')].status").value(org.hamcrest.Matchers
                        .contains("UNCHANGED")))
                .andExpect(jsonPath("$.lines[?(@.proposedPositionRef == 'NEW-ANALYST')].status")
                        .value(org.hamcrest.Matchers.contains("NO_POSITION")));

        // a user without position rights neither sees nor applies it
        TestUser outsider = FIX.user(w.tenant(), "outsider@test.local");
        mvc.perform(get("/api/v1/core/headcount-proposals/" + proposal).with(as(outsider)))
                .andExpect(status().isForbidden());

        // apply: the budget is overwritten (absolute) from the plan period start, not before
        postJson(w.owner(), "/api/v1/core/headcount-proposals/" + proposal + "/apply",
                "{\"version\":" + (version(proposal) + 1) + "}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("stale-version"));
        postJson(w.owner(), "/api/v1/core/headcount-proposals/" + proposal + "/apply",
                "{\"note\":\"Theo kế hoạch FY2027\",\"version\":" + version(proposal) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("APPLIED"));
        assertThat(fte(p1, PERIOD)).isEqualByComparingTo("3");
        assertThat(fte(p1, PERIOD.minusDays(1))).isEqualByComparingTo("1");
        assertThat(fte(p2, PERIOD)).isEqualByComparingTo("2");
        // CORE-P2-33: core.HeadcountProposalResolved is outboxed with the outcome of every line
        String applied = resolvedPayload(proposal);
        assertThat((String) JsonPath.read(applied, "$.status")).isEqualTo("APPLIED");
        assertThat((String) JsonPath.read(applied, "$.planId")).isEqualTo(planId.toString());
        assertThat((Integer) JsonPath.read(applied, "$.planVersion")).isEqualTo(1);
        assertThat((String) JsonPath.read(applied, "$.legalEntityId")).isEqualTo(w.le().toString());
        assertThat((String) JsonPath.read(applied, "$.note")).isEqualTo("Theo kế hoạch FY2027");
        assertThat((String) JsonPath.read(applied, "$.effectiveFrom")).isEqualTo(PERIOD.toString());
        assertThat(outcomes(applied, "$.lines[?(@.positionId == '" + p1 + "')]")).containsExactly("APPLIED");
        assertThat((List<String>) JsonPath.read(applied, "$.lines[?(@.positionId == '" + p1 + "')].fte"))
                .containsExactly("3.00");
        assertThat(outcomes(applied, "$.lines[?(@.positionId == '" + p2 + "')]")).containsExactly("UNCHANGED");
        assertThat(outcomes(applied, "$.lines[?(@.proposedPositionRef == 'NEW-ANALYST')]"))
                .containsExactly("NO_POSITION");
        assertThat((List<String>) JsonPath.read(applied, "$.lines[*].planLineId")).hasSize(3);
        postJson(w.owner(), "/api/v1/core/headcount-proposals/" + proposal + "/apply",
                "{\"version\":" + version(proposal) + "}").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("proposal-not-pending"));

        // a revision (v2) then another (v3): v2's pending proposal is superseded; v3 is dismissed with a reason
        UUID plan2 = Ids.newId();
        deliver(w, Ids.newId(), plan(w, plan2, 2, planId, p1, 4, p2));
        UUID plan3 = Ids.newId();
        deliver(w, Ids.newId(), plan(w, plan3, 3, plan2, p1, 5, p2));
        assertThat(ADMIN.queryForObject("select status from core.headcount_proposal where plan_id = ?", String.class,
                plan2)).isEqualTo("SUPERSEDED");
        UUID third = ADMIN.queryForObject("select id from core.headcount_proposal where plan_id = ?", UUID.class, plan3);
        postJson(w.owner(), "/api/v1/core/headcount-proposals/" + third + "/dismiss",
                "{\"reason\":\" \",\"version\":" + version(third) + "}").andExpect(status().isBadRequest());
        postJson(w.owner(), "/api/v1/core/headcount-proposals/" + third + "/dismiss",
                "{\"reason\":\"Chờ ngân sách\",\"version\":" + version(third) + "}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("DISMISSED"))
                .andExpect(jsonPath("$.decisionNote").value("Chờ ngân sách"));
        assertThat(fte(p1, PERIOD)).isEqualByComparingTo("3");
        String dismissed = resolvedPayload(third);
        assertThat((String) JsonPath.read(dismissed, "$.status")).isEqualTo("DISMISSED");
        assertThat((String) JsonPath.read(dismissed, "$.planId")).isEqualTo(plan3.toString());
        assertThat((Integer) JsonPath.read(dismissed, "$.planVersion")).isEqualTo(3);
        assertThat((String) JsonPath.read(dismissed, "$.note")).isEqualTo("Chờ ngân sách");
        assertThat(outcomes(dismissed, "$.lines[?(@.positionId == '" + p1 + "')]")).containsExactly("SKIPPED");
        assertThat(outcomes(dismissed, "$.lines[?(@.proposedPositionRef == 'NEW-ANALYST')]"))
                .containsExactly("NO_POSITION");
        // the superseded v2 proposal was never resolved: no event for it
        UUID second = ADMIN.queryForObject("select id from core.headcount_proposal where plan_id = ?", UUID.class, plan2);
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.outbox_event where event_type = 'core.HeadcountProposalResolved'
                   and aggregate_id = ?""", Integer.class, second)).isZero();
    }
}
