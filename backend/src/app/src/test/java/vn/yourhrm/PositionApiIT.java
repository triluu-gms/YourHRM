package vn.yourhrm;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.annotation.Import;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.core.api.Positions;
import vn.yourhrm.core.api.PositionHolders.Holder;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.OrgPositionTestBeans;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/** Positions (BR-CORE-022), position control (BR-CORE-023), occupancy (BR-CORE-024) and the org chart (BR-CORE-016). */
@Import(OrgPositionTestBeans.class)
class PositionApiIT extends IntegrationTest {

    static final LocalDate TODAY = LocalDate.now(ZoneId.of("Asia/Ho_Chi_Minh"));
    static final LocalDate START = LocalDate.of(2026, 1, 1);

    @Autowired
    List<BusConsumer> consumers;

    @Autowired
    JsonMapper json;

    @Autowired
    Positions positions;

    record World(UUID tenant, TestUser owner, UUID le, OrgUnit root, OrgUnit sales, UUID jobTitle) {
    }

    static World world(String name) {
        UUID tenant = FIX.tenant(name);
        TestUser owner = FIX.owner(tenant);
        UUID le = FIX.legalEntity(tenant, "LE");
        OrgUnit root = FIX.orgUnit(tenant, "ROOT", null, le, null, START, null);
        OrgUnit sales = FIX.orgUnit(tenant, "SALES", root, le, null, START, null);
        UUID job = Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'SALES_REP', 'Nhân viên KD')",
                tenant, job);
        return new World(tenant, owner, le, root, sales, job);
    }

    static String attrs(World w, UUID unit, String fte, String status, UUID reportsTo) {
        return """
                {"jobTitleId":"%s","orgUnitId":"%s","fteBudget":%s,"status":"%s","reportsToPositionId":%s}"""
                .formatted(w.jobTitle(), unit, fte, status, reportsTo == null ? "null" : "\"" + reportsTo + "\"");
    }

    ResultActions create(World w, String code, String attributes) throws Exception {
        return mvc.perform(post("/api/v1/core/positions").with(as(w.owner())).contentType(MediaType.APPLICATION_JSON)
                .content("{\"code\":\"" + code + "\",\"validFrom\":\"" + START + "\",\"attributes\":" + attributes + "}"));
    }

    UUID position(World w, String code, UUID unit, String fte, UUID reportsTo) throws Exception {
        String body = create(w, code, attrs(w, unit, fte, "ACTIVE", reportsTo)).andExpect(status().isCreated())
                .andReturn().getResponse().getContentAsString();
        return UUID.fromString(JsonPath.read(body, "$.id"));
    }

    static int version(UUID position) {
        return ADMIN.queryForObject("select version from core.position where id = ?", Integer.class, position);
    }

    static Holder holder(String no, String fte) {
        return new Holder(UUID.randomUUID(), no, "Employee " + no, new BigDecimal(fte), "PRIMARY", null);
    }

    @Test
    void positionsAreEffectiveDatedSlotsWithValidation() throws Exception {
        World w = world("pos-crud");
        UUID head = position(w, "HEAD", w.sales().id(), "1", null);
        UUID rep = position(w, "REP", w.sales().id(), "3", head);
        create(w, "REP", attrs(w, w.sales().id(), "1", "ACTIVE", null)).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("position-code-taken"));
        create(w, "BAD", attrs(w, UUID.randomUUID(), "1", "ACTIVE", null))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-org-unit"));

        mvc.perform(get("/api/v1/core/positions/" + rep).with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.legalEntityId").value(w.le().toString()))
                .andExpect(jsonPath("$.reportsToCode").value("HEAD"))
                .andExpect(jsonPath("$.jobTitleCode").value("SALES_REP"));

        // a reporting line back to the subordinate is a cycle
        mvc.perform(post("/api/v1/core/positions/" + head + "/versions").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + START.plusMonths(1) + "\",\"attributes\":"
                                + attrs(w, w.sales().id(), "1", "ACTIVE", rep) + ",\"version\":" + version(head) + "}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("position-cycle"));

        // change from a date: the budget grows; history keeps both versions
        mvc.perform(post("/api/v1/core/positions/" + rep + "/versions").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + START.plusMonths(6) + "\",\"attributes\":"
                                + attrs(w, w.sales().id(), "5", "ACTIVE", head) + ",\"version\":" + version(rep) + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.fteBudget").value(5));
        mvc.perform(get("/api/v1/core/positions/" + rep + "/versions").with(as(w.owner())))
                .andExpect(jsonPath("$", hasSize(2)));
        mvc.perform(get("/api/v1/core/positions/" + rep + "?asOf=" + START.plusMonths(2)).with(as(w.owner())))
                .andExpect(jsonPath("$.fteBudget").value(3));
        // a stale writer is refused
        mvc.perform(post("/api/v1/core/positions/" + rep + "/versions").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + START.plusMonths(7) + "\",\"attributes\":"
                                + attrs(w, w.sales().id(), "4", "ACTIVE", head) + ",\"version\":0}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("stale-version"));

        mvc.perform(get("/api/v1/core/positions?orgUnitId=" + w.root().id() + "&includeSubtree=true").with(as(w.owner())))
                .andExpect(jsonPath("$", hasSize(2)));

        // an occupied position cannot be closed
        OrgPositionTestBeans.HOLDERS.put(rep, List.of(holder("E1", "1")));
        mvc.perform(post("/api/v1/core/positions/" + rep + "/status").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + TODAY.plusDays(1) + "\",\"status\":\"CLOSED\",\"version\":"
                                + version(rep) + "}"))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("position-occupied"));
        OrgPositionTestBeans.HOLDERS.remove(rep);
        mvc.perform(post("/api/v1/core/positions/" + rep + "/status").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + TODAY.plusDays(1) + "\",\"status\":\"CLOSED\",\"version\":"
                                + version(rep) + "}"))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("CLOSED"));

        // without core.position.view nothing is visible
        TestUser nobody = FIX.user(w.tenant(), "nobody-pos@test.local");
        mvc.perform(get("/api/v1/core/positions").with(as(nobody))).andExpect(status().isForbidden());
    }

    /** CORE-P2-38: the Java contract People calls before saving an assignment (system-to-system, no user). */
    @Test
    void checkAssignmentIsTheRulePeopleFollows() throws Exception {
        World w = world("pos-contract");
        UUID rep = position(w, "REP", w.sales().id(), "1", null);
        UUID frozen = position(w, "FRZ", w.sales().id(), "1", null);
        ADMIN.update("update core.position_version set status = 'FROZEN' where position_id = ?", frozen);
        UUID le2 = FIX.legalEntity(w.tenant(), "LE2");
        Holder held = holder("E1", "1");
        OrgPositionTestBeans.HOLDERS.put(rep, List.of(held));
        LocalDate day = TODAY.plusDays(3);
        try {
            mvc.perform(put("/api/v1/core/settings/core.position_control").with(as(w.owner()))
                            .contentType(MediaType.APPLICATION_JSON)
                            .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\",\"value\":\"STRICT\"}"))
                    .andExpect(status().isOk());
            TenantContext.callWith(new TenantContext(w.tenant(), null, "people", "t", null), () -> {
                // STRICT: no position, a full seat, a frozen seat
                var none = positions.checkAssignment(w.le(), null, null, day, null);
                assertThat(none.decision()).isEqualTo("BLOCK");
                assertThat(none.reasons()).containsExactly(Positions.POSITION_REQUIRED);
                assertThat(none.asOf()).isEqualTo(day);
                var full = positions.checkAssignment(w.le(), rep, new BigDecimal("0.5"), day, null);
                assertThat(full.blocked()).isTrue();
                assertThat(full.reasons()).containsExactly(Positions.POSITION_FULL);
                assertThat(full.requestedFte()).isEqualByComparingTo("0.5");
                assertThat(full.filledFte()).isEqualByComparingTo("1");
                assertThat(full.positionOrgUnitId()).isEqualTo(w.sales().id());
                assertThat(full.positionLegalEntityId()).isEqualTo(w.le());
                // the holder's own change is not counted against the seat
                var own = positions.checkAssignment(w.le(), rep, BigDecimal.ONE, day, held.employmentId());
                assertThat(own.decision()).isEqualTo("OK");
                assertThat(own.remainingFte()).isEqualByComparingTo("1");
                assertThat(positions.checkAssignment(w.le(), frozen, BigDecimal.ONE, day, null).reasons())
                        .containsExactly(Positions.POSITION_FROZEN);
                // another legal entity (its own setting is OFF) and an unknown position block anyway
                var other = positions.checkAssignment(le2, rep, BigDecimal.ONE, day, held.employmentId());
                assertThat(other.mode()).isEqualTo("OFF");
                assertThat(other.reasons()).containsExactly(Positions.POSITION_OTHER_LEGAL_ENTITY);
                assertThat(other.blocked()).isTrue();
                assertThat(positions.checkAssignment(le2, UUID.randomUUID(), null, day, null).reasons())
                        .containsExactly(Positions.UNKNOWN_POSITION);
                assertThat(positions.checkAssignment(le2, null, null, day, null).decision()).isEqualTo("OK");
                // Positions.find(id, date) works outside any caller transaction
                assertThat(positions.find(rep, day)).isPresent();
                return null;
            });
        } finally {
            OrgPositionTestBeans.HOLDERS.remove(rep);
        }
    }

    @Test
    void positionControlAndOccupancyIncludeHoldersAndRecruitment() throws Exception {
        World w = world("pos-control");
        UUID rep = position(w, "REP", w.sales().id(), "2", null);
        OrgPositionTestBeans.HOLDERS.put(rep, List.of(holder("E1", "1"), holder("E2", "0.5")));

        String base = "/api/v1/core/positions/control-check?legalEntityId=" + w.le() + "&positionId=" + rep;
        String check = base + "&fte=1";
        mvc.perform(get(check).with(as(w.owner()))).andExpect(jsonPath("$.mode").value("OFF"))
                .andExpect(jsonPath("$.decision").value("OK"));
        mvc.perform(put("/api/v1/core/settings/core.position_control").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\",\"value\":\"SOFT\"}"))
                .andExpect(status().isOk());
        mvc.perform(get(check).with(as(w.owner()))).andExpect(jsonPath("$.mode").value("SOFT"))
                .andExpect(jsonPath("$.decision").value("WARN"))
                .andExpect(jsonPath("$.reasons[0]").value("position-full"))
                .andExpect(jsonPath("$.remainingFte").value(0.5));
        mvc.perform(put("/api/v1/core/settings/core.position_control").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"level\":\"TENANT\",\"value\":\"STRICT\"}"))
                .andExpect(status().isOk());
        // the legal entity value still wins over the tenant value
        mvc.perform(get(check).with(as(w.owner()))).andExpect(jsonPath("$.mode").value("SOFT"));
        mvc.perform(put("/api/v1/core/settings/core.position_control").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\",\"value\":\"STRICT\"}"))
                .andExpect(status().isOk());
        mvc.perform(get(base + "&fte=0.5").with(as(w.owner()))).andExpect(jsonPath("$.decision").value("OK"));
        mvc.perform(get(check).with(as(w.owner()))).andExpect(jsonPath("$.decision").value("BLOCK"));
        // STRICT: the budget cannot drop below the filled FTE
        mvc.perform(post("/api/v1/core/positions/" + rep + "/versions").with(as(w.owner()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"effectiveFrom\":\"" + TODAY + "\",\"attributes\":"
                                + attrs(w, w.sales().id(), "1", "ACTIVE", null) + ",\"version\":" + version(rep) + "}"))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("fte-below-filled"));

        // a requisition from Recruitment for the seat counts as "in recruitment"
        deliverRequisition(w, rep, "APPROVED", 2);
        mvc.perform(get("/api/v1/core/positions/occupancy?orgUnitId=" + w.sales().id() + "&holders=true")
                        .with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.fteBudget").value(2))
                .andExpect(jsonPath("$.filledFte").value(1.5))
                .andExpect(jsonPath("$.vacantFte").value(0.5))
                .andExpect(jsonPath("$.inRecruitment").value(2))
                .andExpect(jsonPath("$.rows[0].holders", hasSize(2)));
        deliverRequisition(w, rep, "FILLED", 0);
        mvc.perform(get("/api/v1/core/positions/occupancy?orgUnitId=" + w.sales().id()).with(as(w.owner())))
                .andExpect(jsonPath("$.inRecruitment").value(0));

        // the org chart shows units with their seats and holders
        mvc.perform(get("/api/v1/core/org-chart?root=" + w.root().id() + "&positions=true").with(as(w.owner())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.units", hasSize(2)))
                .andExpect(jsonPath("$.units[?(@.code == 'SALES')].positionCount").value(1))
                .andExpect(jsonPath("$.units[?(@.code == 'SALES')].holderCount").value(2))
                .andExpect(jsonPath("$.positions[0].holders", hasSize(2)))
                .andExpect(jsonPath("$.positions[0].vacant").value(true));
        OrgPositionTestBeans.HOLDERS.remove(rep);
    }

    private UUID requisition;

    private void deliverRequisition(World w, UUID position, String status, int open) throws Exception {
        if (requisition == null) {
            requisition = UUID.randomUUID();
        }
        Map<String, Object> p = new LinkedHashMap<>();
        p.put("requisitionId", requisition);
        p.put("code", "REQ-1");
        p.put("legalEntityId", w.le());
        p.put("orgUnitId", w.sales().id());
        p.put("positionId", position);
        p.put("status", status);
        p.put("vacancies", 2);
        p.put("filledCount", 2 - open);
        p.put("reservedCount", 0);
        p.put("openVacancies", open);
        BusEvent e = new BusEvent(Ids.newId(), "rec.RequisitionStatusChanged", 1, "rec", w.tenant(), w.le(),
                "requisition", requisition, Instant.now(), TODAY, null, false, false, json.writeValueAsString(p));
        BusConsumer consumer = consumers.stream().filter(c -> c.name().equals("core.RecruitmentRequisitions"))
                .findFirst().orElseThrow();
        TenantContext.callWith(new TenantContext(w.tenant(), null, "bus", "t", null), () -> {
            consumer.handle(e);
            return null;
        });
    }
}
