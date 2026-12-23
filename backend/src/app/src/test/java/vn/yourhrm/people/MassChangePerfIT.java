package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.Duration;
import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Tag;
import org.junit.jupiter.api.Test;

/**
 * Dev1 ppl-p2, NFR-PPL-004: a mass change of {@code -Dperf.massChangeRows} (default 5,000) employees completes in at
 * most 10 minutes after approval (one transaction and one decision per employee). Tag {@code perf}: excluded from
 * {@code test}; run with {@code ./gradlew :app:perfTest --tests vn.yourhrm.people.MassChangePerfIT}. With
 * {@code -Dperf.enforce=false} the time is only reported.
 */
@Tag("perf")
class MassChangePerfIT extends AssignmentTestSupport {

    private static final Duration BUDGET = Duration.ofMinutes(10);   // NFR-PPL-004

    @Test
    void fiveThousandEmployeesAreChangedWithinTenMinutes() throws Exception {
        int rows = Integer.getInteger("perf.massChangeRows", 5_000);
        boolean enforce = !"false".equalsIgnoreCase(System.getProperty("perf.enforce", "true"));
        World w = world("mass-change-perf");
        LocalDate hire = TODAY.minusYears(2);
        ADMIN.update("""
                with s as (select g, gen_random_uuid() as pid, gen_random_uuid() as eid from generate_series(1, ?) g),
                     ip as (insert into hr.person (tenant_id, id, family_name, given_name, full_name, birth_date,
                                   gender_code)
                            select cast(? as uuid), pid, 'Perf', 'NV' || g, 'Perf NV' || g, date '1990-01-01', 'F'
                              from s),
                     ie as (insert into hr.employment (tenant_id, id, person_id, legal_entity_id, employee_no,
                                   hire_date, original_hire_date, seniority_date, status, worker_category_code)
                            select cast(? as uuid), eid, pid, cast(? as uuid), 'P' || g, ?, ?, ?, 'ACTIVE', 'EMPLOYEE'
                              from s)
                insert into hr.assignment (tenant_id, id, assignment_key, employment_id, assignment_type,
                       legal_entity_id, paying_legal_entity_id, org_unit_id, action_code, valid_from)
                select cast(? as uuid), gen_random_uuid(), gen_random_uuid(), eid, 'PRIMARY', cast(? as uuid),
                       cast(? as uuid), cast(? as uuid), 'HIRE', ? from s""",
                rows, w.tenant(), w.tenant(), w.le(), hire, hire, hire, w.tenant(), w.le(), w.le(), w.unit().id(),
                hire);

        long c0 = System.nanoTime();
        UUID batch = UUID.fromString(read(postJson(w.hr(), "/api/v1/people/mass-changes", """
                {"title":"Perf","reasonCode":"TRANSFER","effectiveDate":"%s","template":{"orgUnitId":"%s"},
                 "orgUnitIds":["%s"]}""".formatted(TODAY, w.unit2().id(), w.unit().id()))
                .andExpect(status().isCreated()), "$.id"));
        postJson(w.hr(), "/api/v1/people/mass-changes/" + batch + "/submit", "{}").andExpect(status().isOk());
        System.out.printf("[perf] mass change created + submitted in %d ms%n", (System.nanoTime() - c0) / 1_000_000);

        long t0 = System.nanoTime();
        decide(w.approver(), batch, "APPROVE");
        String s;
        do {
            Thread.sleep(1000);
            s = read(mvc.perform(get("/api/v1/people/mass-changes/" + batch).with(as(w.hr()))), "$.status");
        } while (!s.startsWith("COMPLETED") && System.nanoTime() - t0 < BUDGET.multipliedBy(2).toNanos());
        Duration took = Duration.ofNanos(System.nanoTime() - t0);
        int applied = read(mvc.perform(get("/api/v1/people/mass-changes/" + batch).with(as(w.hr()))), "$.applied");
        System.out.printf("[perf] mass change of %d employees: %s, %d applied in %d s (%.1f rows/s)%n", rows + 2, s,
                applied, took.toSeconds(), applied * 1000.0 / Math.max(1, took.toMillis()));
        assertThat(s).isEqualTo("COMPLETED");
        assertThat(applied).isEqualTo(rows + 2);   // + the world's manager and employee
        if (enforce) {
            assertThat(took).isLessThanOrEqualTo(BUDGET);
        }
    }
}
