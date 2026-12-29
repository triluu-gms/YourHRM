package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.sql.Date;
import java.time.LocalDate;
import java.time.YearMonth;
import java.time.Instant;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import org.springframework.test.web.servlet.request.MockHttpServletRequestBuilder;
import vn.yourhrm.people.api.PeoplePermissions;
import vn.yourhrm.saas.api.SaasPermissions;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;

/**
 * Report designer (BR-SAAS-049), role dashboards (BR-SAAS-050) and HR analytics (BR-SAAS-051) on governed datasets
 * (D-dev4-12 (b)): the viewer's own scope and masking apply to shared designs and dashboards, no free SQL, tenant
 * isolation.
 */
class AnalyticsIT extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);

    record World(UUID tenant, UUID le1, UUID le2, TestUser designer, TestUser scopedViewer) {
    }

    World world(String slug) {
        UUID tenant = FIX.tenant(slug);
        UUID le1 = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        OrgUnit u1 = FIX.orgUnit(tenant, "U1", null, le1, null, TestFixtures.EPOCH, null);
        OrgUnit u2 = FIX.orgUnit(tenant, "U2", null, le2, null, TestFixtures.EPOCH, null);
        PPL.employee(tenant, le1, u1, "Nguyễn Thị", "Ánh", LocalDate.of(2025, 1, 6));
        PPL.employee(tenant, le1, u1, "Lê Văn", "Bình", LocalDate.of(2025, 3, 3));
        PPL.employee(tenant, le2, u2, "Trần Văn", "Đức", LocalDate.of(2025, 1, 6));
        TestUser designer = PPL.userWith(tenant, "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW,
                SaasPermissions.REPORT_DESIGN_CREATE, SaasPermissions.DASHBOARD_VIEW, SaasPermissions.DASHBOARD_UPDATE,
                SaasPermissions.ANALYTICS_VIEW);
        TestUser scoped = PPL.userWith(tenant, "LEGAL_ENTITY", List.of(le1), PeoplePermissions.EMPLOYEE_VIEW,
                SaasPermissions.DASHBOARD_VIEW, SaasPermissions.ANALYTICS_VIEW);
        return new World(tenant, le1, le2, designer, scoped);
    }

    ResultActions json(TestUser user, MockHttpServletRequestBuilder b, String body) throws Exception {
        return mvc.perform(b.with(as(user)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static final String BY_LE = "{\"name\":\"Headcount by legal entity\",\"datasetCode\":\"hr.employee_roster\","
            + "\"visualization\":\"BAR\",\"visibility\":\"TENANT\",\"spec\":{\"dimensions\":[\"legalEntityId\"],"
            + "\"measures\":[{\"aggregate\":\"COUNT\"}],\"limit\":100}}";

    @Test
    void designsRunWithTheViewersScopeAndDashboardsAreSharedByAudience() throws Exception {
        World w = world("an-design");
        mvc.perform(get("/api/v1/saas/analytics/datasets").with(as(w.designer()))).andExpect(status().isOk())
                .andExpect(jsonPath("$[*].reports[*].code", org.hamcrest.Matchers.hasItem("hr.employee_roster")));
        json(w.designer(), post("/api/v1/saas/analytics/designs/preview"), "{\"datasetCode\":\"hr.employee_roster\","
                + "\"spec\":{\"measures\":[{\"aggregate\":\"COUNT\"}]}}").andExpect(status().isOk())
                .andExpect(jsonPath("$.rows[0][0]").value(3));
        // closed lists only: an unknown column or operator is refused
        json(w.designer(), post("/api/v1/saas/analytics/designs"), "{\"name\":\"x\",\"datasetCode\":"
                + "\"hr.employee_roster\",\"spec\":{\"dimensions\":[\"salary; drop table hr.person\"]}}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-spec"));
        json(w.designer(), post("/api/v1/saas/analytics/designs"), "{\"name\":\"x\",\"datasetCode\":"
                + "\"hr.employee_roster\",\"spec\":{\"filters\":[{\"column\":\"status\",\"operator\":\"LIKE\"}]}}")
                .andExpect(status().isUnprocessableContent());
        // birth date is PII: a viewer without the PII level sees it masked even inside a design
        String id = JsonPath.read(json(w.designer(), post("/api/v1/saas/analytics/designs"), BY_LE)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(post("/api/v1/saas/analytics/designs/" + id + "/run").with(as(w.designer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.rows.length()").value(2));

        // a dashboard shown to the holders of hr.employee.view: the scoped viewer sees only legal entity 1
        String dash = JsonPath.read(json(w.designer(), post("/api/v1/saas/analytics/dashboards"),
                "{\"name\":\"HR\",\"audiencePermissions\":[\"" + PeoplePermissions.EMPLOYEE_VIEW + "\"],"
                        + "\"widgets\":[{\"designId\":\"" + id + "\",\"title\":\"By LE\"}]}")
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        mvc.perform(get("/api/v1/saas/analytics/dashboards").with(as(w.scopedViewer())))
                .andExpect(jsonPath("$[?(@.id == '" + dash + "')]").exists());
        mvc.perform(get("/api/v1/saas/analytics/dashboards/" + dash + "/render").with(as(w.scopedViewer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].result.rows.length()").value(1))
                .andExpect(jsonPath("$[0].result.rows[0][0]").value(w.le1().toString()))
                .andExpect(jsonPath("$[0].result.rows[0][1]").value(2));
        mvc.perform(get("/api/v1/saas/analytics/dashboards/" + dash + "/render").with(as(w.designer())))
                .andExpect(jsonPath("$[0].result.rows.length()").value(2));
        // the viewer may not change it; a private design cannot go on a shared dashboard
        json(w.scopedViewer(), put("/api/v1/saas/analytics/dashboards/" + dash), "{\"name\":\"x\"}")
                .andExpect(status().isForbidden());
        String priv = JsonPath.read(json(w.designer(), post("/api/v1/saas/analytics/designs"),
                BY_LE.replace("TENANT", "PRIVATE")).andReturn().getResponse().getContentAsString(), "$.id");
        json(w.designer(), put("/api/v1/saas/analytics/dashboards/" + dash), "{\"name\":\"HR\","
                + "\"audiencePermissions\":[\"" + PeoplePermissions.EMPLOYEE_VIEW + "\"],\"widgets\":[{\"designId\":\""
                + priv + "\"}]}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("design-not-shared"));

        // isolation
        World other = world("an-design-other");
        mvc.perform(get("/api/v1/saas/analytics/designs/" + id).with(as(other.designer())))
                .andExpect(status().isNotFound());
        mvc.perform(get("/api/v1/saas/analytics/dashboards/" + dash + "/render").with(as(other.designer())))
                .andExpect(status().isNotFound());
        mvc.perform(delete("/api/v1/saas/analytics/designs/" + priv).with(as(w.designer())))
                .andExpect(status().isNoContent());
    }

    @Autowired
    List<BusConsumer> consumers;

    /** Delivers a Core role event to {@code saas.AnalyticsRoles} as the bus would (the bus is off in tests). */
    void roleEvent(UUID tenant, String type, String payload) throws Exception {
        BusConsumer c = consumers.stream().filter(x -> x.name().equals("saas.AnalyticsRoles")).findFirst().orElseThrow();
        c.handle(new BusEvent(UUID.randomUUID(), type, 1, "core", tenant, null, "core.user_account", null,
                Instant.now(), null, null, false, false, payload));
    }

    @Test
    void aDashboardSharedWithARoleIsSeenByItsHoldersOnly() throws Exception {
        World w = world("an-roles");
        String id = JsonPath.read(json(w.designer(), post("/api/v1/saas/analytics/designs"), BY_LE)
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString(), "$.id");
        // the viewer may open dashboards (role A) and holds the audience role CEO_AN (role B), scoped to LE1
        TestUser viewer = PPL.userWith(w.tenant(), "LEGAL_ENTITY", List.of(w.le1()), SaasPermissions.DASHBOARD_VIEW);
        UUID ceo = FIX.role(w.tenant(), "CEO_AN", false, PeoplePermissions.EMPLOYEE_VIEW);
        UUID assignment = FIX.assign(viewer, ceo, "LEGAL_ENTITY", List.of(w.le1()), true, TestFixtures.EPOCH, null);
        TestUser outsider = PPL.userWith(w.tenant(), "TENANT", List.of(), SaasPermissions.DASHBOARD_VIEW,
                PeoplePermissions.EMPLOYEE_VIEW);

        mvc.perform(get("/api/v1/saas/analytics/dashboards/audience-roles").with(as(w.designer())))
                .andExpect(status().isOk()).andExpect(jsonPath("$[*].code", org.hamcrest.Matchers.hasItem("CEO_AN")));
        String dash = JsonPath.read(json(w.designer(), post("/api/v1/saas/analytics/dashboards"),
                "{\"name\":\"CEO\",\"audienceRoles\":[\"CEO_AN\"],\"widgets\":[{\"designId\":\"" + id + "\"}]}")
                .andExpect(status().isCreated()).andExpect(jsonPath("$.audienceRoles[0]").value("CEO_AN"))
                .andReturn().getResponse().getContentAsString(), "$.id");

        mvc.perform(get("/api/v1/saas/analytics/dashboards").with(as(viewer)))
                .andExpect(jsonPath("$[?(@.id == '" + dash + "')]").exists());
        // the widget still runs with the viewer's own scope: legal entity 1 only
        mvc.perform(get("/api/v1/saas/analytics/dashboards/" + dash + "/render").with(as(viewer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$[0].result.rows.length()").value(1))
                .andExpect(jsonPath("$[0].result.rows[0][0]").value(w.le1().toString()));
        mvc.perform(get("/api/v1/saas/analytics/dashboards").with(as(outsider)))
                .andExpect(jsonPath("$[?(@.id == '" + dash + "')]").doesNotExist());
        mvc.perform(get("/api/v1/saas/analytics/dashboards/" + dash + "/render").with(as(outsider)))
                .andExpect(status().isNotFound());

        // the role is revoked: Core publishes core.RoleAssignmentChanged, the cached role codes are dropped
        ADMIN.update("delete from core.role_assignment where tenant_id = ? and id = ?", w.tenant(), assignment);
        roleEvent(w.tenant(), "core.RoleAssignmentChanged", "{\"tenantId\":\"" + w.tenant() + "\",\"userAccountId\":\""
                + viewer.userId() + "\",\"assignmentId\":\"" + assignment + "\",\"change\":\"REVOKED\"}");
        mvc.perform(get("/api/v1/saas/analytics/dashboards").with(as(viewer)))
                .andExpect(jsonPath("$[?(@.id == '" + dash + "')]").doesNotExist());
        mvc.perform(get("/api/v1/saas/analytics/dashboards/" + dash + "/render").with(as(viewer)))
                .andExpect(status().isNotFound());

        // granted again: core.RoleChanged evicts the whole tenant
        FIX.assign(viewer, ceo, "LEGAL_ENTITY", List.of(w.le1()), true, TestFixtures.EPOCH, null);
        roleEvent(w.tenant(), "core.RoleChanged", "{\"tenantId\":\"" + w.tenant() + "\",\"roleId\":\"" + ceo + "\"}");
        mvc.perform(get("/api/v1/saas/analytics/dashboards").with(as(viewer)))
                .andExpect(jsonPath("$[?(@.id == '" + dash + "')]").exists());

        // a role code is a code, not free text
        json(w.designer(), post("/api/v1/saas/analytics/dashboards"), "{\"name\":\"x\",\"audienceRoles\":[\"a b;\"],"
                + "\"widgets\":[{\"designId\":\"" + id + "\"}]}").andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-audience"));
    }

    @Test
    void hrMetricsCountHeadcountHiresAndLeaversInTheViewersScope() throws Exception {
        World w = world("an-metrics");
        // one leaver of legal entity 2 this month
        YearMonth now = YearMonth.now(java.time.ZoneId.of("Asia/Ho_Chi_Minh"));
        ADMIN.update("update hr.employment set status = 'TERMINATED', end_date = ? where tenant_id = ?"
                + " and legal_entity_id = ?", Date.valueOf(now.atDay(1)), w.tenant(), w.le2());
        String body = mvc.perform(get("/api/v1/saas/analytics/hr-metrics?from=" + now.minusMonths(1) + "&to=" + now)
                .with(as(w.designer()))).andExpect(status().isOk()).andExpect(jsonPath("$.months.length()").value(2))
                .andReturn().getResponse().getContentAsString();
        assertThat((Integer) JsonPath.read(body, "$.months[0].headcount")).isEqualTo(3);
        assertThat((Integer) JsonPath.read(body, "$.months[1].headcount")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(body, "$.months[1].leavers")).isEqualTo(1);
        assertThat(body).doesNotContain("Ánh").doesNotContain("Đức");
        mvc.perform(get("/api/v1/saas/analytics/hr-metrics?from=" + now.minusMonths(1) + "&to=" + now)
                .with(as(w.scopedViewer()))).andExpect(jsonPath("$.months[1].headcount").value(2))
                .andExpect(jsonPath("$.months[1].leavers").value(0));
        mvc.perform(get("/api/v1/saas/analytics/hr-metrics?from=2020-01&to=2026-12").with(as(w.designer())))
                .andExpect(status().isUnprocessableContent());
        TestUser noAnalytics = PPL.userWith(w.tenant(), "TENANT", List.of(), PeoplePermissions.EMPLOYEE_VIEW);
        mvc.perform(get("/api/v1/saas/analytics/hr-metrics").with(as(noAnalytics))).andExpect(status().isForbidden());
    }
}
