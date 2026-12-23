package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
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
import vn.yourhrm.people.api.ReorgPackageSource.EmployeeMapping;
import vn.yourhrm.support.TestReorgPackageSource;

/**
 * Dev1 ppl-p2, BR-PPL-039: on {@code core.ReorgActivated} People moves the mapped employees (new PRIMARY version and
 * an individual REORG decision each), keeps unmapped ones as a fix list, publishes
 * {@code people.ReorgMappingCompleted}, replies to Core, and does it again after a fix and re-run. Core's package is a
 * fake until Core P2 is integrated (PPL-INTEGRATE).
 */
class ReorgMappingIT extends AssignmentTestSupport {

    @Autowired
    ReorgActivations activations;

    String awaitFinished(UUID packageId) throws InterruptedException {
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

    @Test
    void anActivatedPackageMovesTheMappedEmployeesAndReportsTheFixList() throws Exception {
        World w = world("reorg-mapping");
        UUID pkg = UUID.randomUUID();
        LocalDate eff = TODAY.minusDays(2);
        TestReorgPackageSource.define(pkg, List.of(
                new EmployeeMapping(UUID.randomUUID(), w.emp().employmentId(), w.emp().assignmentKey(),
                        w.unit().id(), w.unit2().id(), null, null, "READY"),
                new EmployeeMapping(UUID.randomUUID(), w.manager().employmentId(), w.manager().assignmentKey(),
                        w.unit().id(), null, null, null, "READY")));
        UUID eventId = UUID.randomUUID();

        assertThat(as(w.hr(), () -> activations.reorgActivated(eventId, pkg, "RO-2026-01", eff)))
                .isEqualTo(Outcome.PROCESSED);
        assertThat(awaitFinished(pkg)).isEqualTo("COMPLETED_WITH_ERRORS");

        assertThat(ADMIN.queryForObject("""
                select org_unit_id from hr.assignment where employment_id = ? and assignment_type = 'PRIMARY'
                   and superseded_at is null and valid_during @> ?::date""", UUID.class, w.emp().employmentId(), eff))
                .isEqualTo(w.unit2().id());
        assertThat(ADMIN.queryForObject("select decision_type_code from hr.decision where employment_id = ?",
                String.class, w.emp().employmentId())).isEqualTo("REORG");
        List<String> done = events(w.tenant(), "people.ReorgMappingCompleted");
        assertThat(done).hasSize(1);
        assertThat((Integer) JsonPath.read(done.getFirst(), "$.moved")).isEqualTo(1);
        assertThat((Integer) JsonPath.read(done.getFirst(), "$.failed")).isEqualTo(1);
        assertThat((String) JsonPath.read(done.getFirst(), "$.failures[0].errorCode")).isEqualTo("mapping-missing");
        assertThat((String) JsonPath.read(done.getFirst(), "$.packageId")).isEqualTo(pkg.toString());
        assertThat(TestReorgPackageSource.replies(pkg)).hasSize(1);
        assertThat(TestReorgPackageSource.replies(pkg).getFirst().moved()).isEqualTo(1);

        // redelivery and a second event of the same package do nothing
        assertThat(as(w.hr(), () -> activations.reorgActivated(eventId, pkg, "RO-2026-01", eff)))
                .isEqualTo(Outcome.DUPLICATE);
        assertThat(as(w.hr(), () -> activations.reorgActivated(UUID.randomUUID(), pkg, "RO-2026-01", eff)))
                .isEqualTo(Outcome.SKIPPED);

        // HR fixes the unmapped row and re-runs: the package is reported again, now complete
        UUID batch = ADMIN.queryForObject("select id from hr.mass_change_batch where reorg_package_id = ?",
                UUID.class, pkg);
        mvc.perform(get("/api/v1/people/mass-changes/" + batch).with(as(w.hr())))
                .andExpect(jsonPath("$.kind").value("REORG"))
                .andExpect(jsonPath("$.reorgPackageCode").value("RO-2026-01"));
        UUID failed = UUID.fromString(read(mvc.perform(get("/api/v1/people/mass-changes/" + batch + "/items")
                .with(as(w.hr())).param("status", "FAILED")), "$[0].id"));
        mvc.perform(put("/api/v1/people/mass-changes/" + batch + "/items/" + failed + "/target").with(as(w.hr()))
                        .contentType(MediaType.APPLICATION_JSON)
                        .content("{\"orgUnitId\":\"%s\"}".formatted(w.unit2().id())))
                .andExpect(status().isOk());
        postJson(w.hr(), "/api/v1/people/mass-changes/" + batch + "/rerun", "{}").andExpect(status().isOk());
        assertThat(awaitFinished(pkg)).isEqualTo("COMPLETED");
        done = events(w.tenant(), "people.ReorgMappingCompleted");
        assertThat(done).hasSize(2);
        assertThat((Integer) JsonPath.read(done.get(1), "$.moved")).isEqualTo(2);
        assertThat((Integer) JsonPath.read(done.get(1), "$.failed")).isEqualTo(0);
        assertThat(TestReorgPackageSource.replies(pkg)).hasSize(2);
    }
}
