package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.people.api.IntegrationInbox.Outcome;
import vn.yourhrm.people.api.ReorgActivations;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Dev1 ppl-p2, BR-PPL-039 on Core's real reorganisation packages (BR-CORE-014): Core lists the unit's members through
 * People's {@code OrgUnitMembers}; when the Tenant Owner's package is activated ({@code core.ReorgActivated} /
 * {@code OrgRestructured}, in-process after commit) People moves the mapped employees (new PRIMARY version and an
 * individual REORG decision each), keeps the rows it could not move as a fix list, publishes
 * {@code people.ReorgMappingCompleted} and replies to Core ({@code ReorgMappings.mappingCompleted}), which closes the
 * package as ACTIVE or ACTIVATED_WITH_ERRORS. After a fix and re-run People reports again.
 */
class ReorgMappingIT extends AssignmentTestSupport {

    @Autowired
    ReorgActivations activations;

    static String awaitFinished(UUID packageId) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            List<String> s = ADMIN.queryForList("select status from hr.mass_change_batch where reorg_package_id = ?",
                    String.class, packageId);
            if (!s.isEmpty() && s.getFirst().startsWith("COMPLETED")) {
                return s.getFirst();
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Reorg run of " + packageId + " did not finish");
    }

    static String awaitPackage(UUID packageId) throws InterruptedException {
        for (int i = 0; i < 300; i++) {
            String s = ADMIN.queryForObject("select status from core.reorg_package where id = ?", String.class,
                    packageId);
            if (!"ACTIVATING".equals(s)) {
                return s;
            }
            Thread.sleep(100);
        }
        throw new AssertionError("Reorg package " + packageId + " stayed ACTIVATING");
    }

    static String awaitPackage(UUID packageId, String expected) throws InterruptedException {
        String s = null;
        for (int i = 0; i < 300; i++) {
            s = ADMIN.queryForObject("select status from core.reorg_package where id = ?", String.class, packageId);
            if (expected.equals(s)) {
                return s;
            }
            Thread.sleep(100);
        }
        return s;
    }

    UUID corePosition(TestUser owner, UUID jobTitle, String code, UUID unit) throws Exception {
        return UUID.fromString(read(postJson(owner, "/api/v1/core/positions", """
                {"code":"%s","validFrom":"%s","attributes":{"jobTitleId":"%s","orgUnitId":"%s","fteBudget":1,
                 "status":"ACTIVE"}}""".formatted(code, HIRE, jobTitle, unit)).andExpect(status().isCreated()), "$.id"));
    }

    void positionControl(TestUser owner, UUID le, String mode) throws Exception {
        mvc.perform(put("/api/v1/core/settings/core.position_control").with(as(owner))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"level\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + le + "\",\"value\":\"" + mode + "\"}"))
                .andExpect(status().isOk());
    }

    UUID mergePackage(TestUser owner, World w, String code, LocalDate eff) throws Exception {
        UUID p = UUID.fromString(read(postJson(owner, "/api/v1/core/reorg-packages", """
                {"code":"%s","name":"Tái cơ cấu %s","effectiveDate":"%s","legalEntityId":"%s"}"""
                .formatted(code, code, eff, w.le())).andExpect(status().isCreated()), "$.id"));
        postJson(owner, "/api/v1/core/reorg-packages/" + p + "/changes", """
                {"changeType":"MERGE","orgUnitId":"%s","targetOrgUnitId":"%s"}"""
                .formatted(w.unit().id(), w.unit2().id())).andExpect(status().isOk());
        return p;
    }

    void submit(TestUser owner, UUID p) throws Exception {
        int version = ADMIN.queryForObject("select version from core.reorg_package where id = ?", Integer.class, p);
        postJson(owner, "/api/v1/core/reorg-packages/" + p + "/submit",
                "{\"retroReason\":null,\"version\":" + version + "}").andExpect(status().isOk());
    }

    @Test
    void anActivatedCorePackageMovesTheMappedEmployeesAndReportsTheFixList() throws Exception {
        World w = world("reorg-mapping");
        TestUser owner = FIX.owner(w.tenant());
        UUID job = Ids.newId();
        ADMIN.update("insert into core.job_title (tenant_id, id, code, name_vi) values (?, ?, 'NV', 'Nhân viên')",
                w.tenant(), job);
        // a full seat in the target unit: the manager's mapping to it fails under STRICT position control
        UUID seat = corePosition(owner, job, "U2-01", w.unit2().id());
        Employee holder = PPL.employee(w.tenant(), w.le(), w.unit2(), "Lê", "Giữ", HIRE);
        postJson(w.hr(), "/api/v1/people/employments/" + holder.employmentId() + "/assignments/changes", """
                {"reasonCode":"MANAGER_CHANGE","effectiveDate":"%s","attributes":{"orgUnitId":"%s","positionId":"%s"}}"""
                .formatted(HIRE.plusDays(1), w.unit2().id(), seat)).andExpect(jsonPath("$.status").value("APPLIED"));
        positionControl(owner, w.le(), "STRICT");

        UUID p = mergePackage(owner, w, "RO-2026-01", TODAY);
        // Core finds U1's employees through People (OrgUnitMembers): unmapped, the package is not valid
        mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/impact").with(as(owner)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.valid").value(false))
                .andExpect(jsonPath("$.issues[?(@.code=='unmapped-employee')]", hasSize(2)));
        mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/mappings/auto").with(as(owner)))
                .andExpect(status().isOk());
        ADMIN.update("update core.reorg_mapping set to_position_id = ? where reorg_package_id = ? and employment_id = ?",
                seat, p, w.manager().employmentId());
        // CORE-P2-38: STRICT requires a position (Core's single rule), so the other employee gets a vacant seat
        UUID vacant = corePosition(owner, job, "U2-02", w.unit2().id());
        ADMIN.update("""
                update core.reorg_mapping set to_position_id = ? where reorg_package_id = ? and mapping_type = 'EMPLOYEE'
                   and employment_id <> ?""", vacant, p, w.manager().employmentId());
        mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/impact").with(as(owner)))
                .andExpect(jsonPath("$.valid").value(true));

        // the Tenant Owner's package is self-approved and, effective today, activated: People runs the mapping
        submit(owner, p);
        assertThat(awaitFinished(p)).isEqualTo("COMPLETED_WITH_ERRORS");
        assertThat(awaitPackage(p)).isEqualTo("ACTIVATED_WITH_ERRORS");
        mvc.perform(get("/api/v1/core/reorg-packages/" + p).with(as(owner)))
                .andExpect(jsonPath("$.movedCount").value(1))
                .andExpect(jsonPath("$.failedCount").value(1));
        assertThat(ADMIN.queryForList("""
                select status || ':' || coalesce(error_message, '') from core.reorg_mapping
                 where reorg_package_id = ? and mapping_type = 'EMPLOYEE' order by status""", String.class, p))
                .containsExactly("APPLIED:", "FAILED:position-full");

        assertThat(ADMIN.queryForObject("""
                select org_unit_id from hr.assignment where employment_id = ? and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date""", UUID.class, w.emp().employmentId(), TODAY))
                .isEqualTo(w.unit2().id());
        assertThat(ADMIN.queryForObject("select decision_type_code from hr.decision where employment_id = ?",
                String.class, w.emp().employmentId())).isEqualTo("REORG");
        List<String> done = events(w.tenant(), "people.ReorgMappingCompleted");
        assertThat(done).hasSize(1);
        assertThat((Integer) JsonPath.read(done.getFirst(), "$.moved")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(done.getFirst(), "$.failed")).isEqualTo(1);
        assertThat((String) JsonPath.read(done.getFirst(), "$.failures[0].errorCode")).isEqualTo("position-full");
        assertThat((String) JsonPath.read(done.getFirst(), "$.packageId")).isEqualTo(p.toString());

        // a later activation event of the same package does nothing
        assertThat(as(w.hr(), () -> activations.reorgActivated(UUID.randomUUID(), p, "RO-2026-01", TODAY)))
                .isEqualTo(Outcome.SKIPPED);

        // HR relaxes position control and re-runs: People reports again, now complete, and Core turns the package ACTIVE (CORE-P2-40)
        positionControl(owner, w.le(), "SOFT");
        UUID batch = ADMIN.queryForObject("select id from hr.mass_change_batch where reorg_package_id = ?",
                UUID.class, p);
        mvc.perform(get("/api/v1/people/mass-changes/" + batch).with(as(w.hr())))
                .andExpect(jsonPath("$.kind").value("REORG"))
                .andExpect(jsonPath("$.reorgPackageCode").value("RO-2026-01"));
        postJson(w.hr(), "/api/v1/people/mass-changes/" + batch + "/rerun", "{}").andExpect(status().isOk());
        assertThat(awaitFinished(p)).isEqualTo("COMPLETED");
        done = events(w.tenant(), "people.ReorgMappingCompleted");
        assertThat(done).hasSize(2);
        assertThat((Integer) JsonPath.read(done.get(1), "$.moved")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(done.get(1), "$.failed")).isEqualTo(0);
        assertThat(ADMIN.queryForObject("""
                select position_id from hr.assignment where employment_id = ? and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date""", UUID.class, w.manager().employmentId(),
                TODAY)).isEqualTo(seat);
        assertThat(awaitPackage(p, "ACTIVE")).isEqualTo("ACTIVE");
    }

    @Test
    void aFullyMappedPackageEndsActive() throws Exception {
        World w = world("reorg-mapping-ok");
        TestUser owner = FIX.owner(w.tenant());
        UUID p = mergePackage(owner, w, "RO-2026-02", TODAY);
        mvc.perform(post("/api/v1/core/reorg-packages/" + p + "/mappings/auto").with(as(owner)))
                .andExpect(status().isOk());
        submit(owner, p);
        assertThat(awaitFinished(p)).isEqualTo("COMPLETED");
        assertThat(awaitPackage(p)).isEqualTo("ACTIVE");
        mvc.perform(get("/api/v1/core/reorg-packages/" + p).with(as(owner)))
                .andExpect(jsonPath("$.movedCount").value(2));
        assertThat(ADMIN.queryForObject("""
                select count(*) from hr.assignment where employment_id in (?, ?) and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date and org_unit_id = ?""", Integer.class,
                w.emp().employmentId(), w.manager().employmentId(), TODAY, w.unit2().id())).isEqualTo(2);
    }
}
