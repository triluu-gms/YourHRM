package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.multipart;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.mock.web.MockMultipartFile;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.people.internal.application.contract.ProbationPaySync;
import vn.yourhrm.people.internal.application.salary.SalaryService;
import vn.yourhrm.people.internal.application.salary.SalaryService.SalaryTerms;
import vn.yourhrm.people.internal.infra.HrDb;
import vn.yourhrm.support.PeopleFixtures.Employee;

/**
 * BR-PPL-051 / BR-PAY-022/024 (review 2026-12-07 Q1, decision PPL-Q1): the signed contract is the source of the
 * probation pay. Signing aligns the salary line with the contract's probation % and starts a 100 % version the day
 * after the probation (published to Payroll), idempotently; an early confirmation moves full pay forward; a cancelled
 * contract gives its full pay back; the employee read API exposes the contract's probation end.
 */
class ProbationPayIT extends AssignmentTestSupport {

    static final byte[] PDF = "%PDF-1.7\n1 0 obj << >> endobj\n%%EOF".getBytes(StandardCharsets.US_ASCII);

    @Autowired
    SalaryService salaries;
    @Autowired
    ProbationPaySync sync;
    @Autowired
    EmployeeDirectory directory;
    @Autowired
    @Qualifier(HrDb.TX)
    PlatformTransactionManager hrTx;

    World probationWorld(String slug) {
        World w = world(slug);
        ContractTestBase.legalParameters(w.tenant());
        return w;
    }

    /** An opening-balance salary from the hire date at 85 % probation pay (the second copy of the %). */
    void openingAt85(World w, UUID employment) throws Exception {
        as(w.hr(), () -> new TransactionTemplate(hrTx).execute(s -> salaries.createInitial(employment,
                new SalaryTerms("GROSS", null, BigDecimal.valueOf(12_000_000), null, null,
                        BigDecimal.valueOf(12_000_000), null, null, null, new BigDecimal("85"), List.of()),
                HIRE, null, null, "OPENING_LOAD")));
    }

    UUID signedContract(World w, UUID employment, LocalDate start, int probationDays, int pct) throws Exception {
        String created = body(postJson(w.hr(), "/api/v1/people/employments/" + employment + "/contracts", """
                {"contractTypeCode":"DEFINITE","startDate":"%s","endDate":"%s","probationDays":%d,
                 "probationLevelCode":"COLLEGE_OR_ABOVE","probationPayPct":%d}"""
                .formatted(start, start.plusYears(2).minusDays(1), probationDays, pct)));
        UUID id = UUID.fromString(JsonPath.read(created, "$.id"));
        mvc.perform(multipart("/api/v1/people/contracts/" + id + "/sign")
                        .file(new MockMultipartFile("file", "scan.pdf", "application/pdf", PDF))
                        .param("version", "0").param("signDate", start.isAfter(TODAY) ? TODAY.toString()
                                : start.toString())
                        .with(as(w.hr())))
                .andExpect(status().isOk()).andExpect(jsonPath("$.status").value("ACTIVE"));
        return id;
    }

    /** Current versions: valid_from, valid_to, probation_pct, auto_origin, origin_contract_id. */
    static List<Map<String, Object>> line(UUID employment) {
        return ADMIN.queryForList("""
                select valid_from, valid_to, probation_pct, auto_origin, origin_contract_id, decision_id
                  from hr.salary_record
                 where employment_id = ? and superseded_at is null
                   and not (superseded_at = recorded_at and coalesce(correction_reason, '') like 'PROPOSAL {%%')
                 order by valid_from""", employment);
    }

    static LocalDate date(Object sqlDate) {
        return ((java.sql.Date) sqlDate).toLocalDate();
    }

    @Test
    void signingAlignsTheSalaryWithTheContractAndStartsFullPayAfterTheProbation() throws Exception {
        World w = probationWorld("prob-pay-sign");
        UUID emp = w.emp().employmentId();
        openingAt85(w, emp);
        assertThat(events(w.tenant(), "people.SalaryChanged")).hasSize(1);

        UUID contract = signedContract(w, emp, HIRE, 60, 90);
        LocalDate full = HIRE.plusDays(60);

        List<Map<String, Object>> line = line(emp);
        assertThat(line).hasSize(2);
        assertThat(date(line.get(0).get("valid_from"))).isEqualTo(HIRE);
        assertThat(date(line.get(0).get("valid_to"))).isEqualTo(full);
        assertThat((BigDecimal) line.get(0).get("probation_pct")).isEqualByComparingTo("90");
        assertThat(line.get(0).get("auto_origin")).isEqualTo("PROBATION_PAY");
        assertThat(date(line.get(1).get("valid_from"))).isEqualTo(full);
        assertThat(line.get(1).get("valid_to")).isNull();
        assertThat(line.get(1).get("probation_pct")).isNull();
        assertThat(line.get(1).get("auto_origin")).isEqualTo("PROBATION_END");
        assertThat(line.get(1).get("origin_contract_id")).isEqualTo(contract);

        // Payroll gets the correction to the contract's % and the 100 % version (both in force: published now)
        List<String> published = events(w.tenant(), "people.SalaryChanged");
        assertThat(published).hasSize(3);
        assertThat(JsonPath.<String>read(published.get(1), "$.changeKind")).isEqualTo("CORRECTION");
        assertThat(((Number) JsonPath.read(published.get(1), "$.probationPct")).intValue()).isEqualTo(90);
        assertThat(JsonPath.<String>read(published.get(2), "$.changeKind")).isEqualTo("CHANGE");
        assertThat(JsonPath.<String>read(published.get(2), "$.validFrom")).isEqualTo(full.toString());
        assertThat(JsonPath.<Object>read(published.get(2), "$.probationPct")).isNull();
        assertThat(JsonPath.<String>read(published.get(2), "$.supersededRecordId")).isNotBlank();

        // idempotent: nothing more to write, nothing more published
        ProbationPaySync.Outcome again = as(w.hr(), () -> new TransactionTemplate(hrTx)
                .execute(s -> sync.sync(emp)));
        assertThat(again.changed()).isFalse();
        assertThat(line(emp)).hasSize(2);
        assertThat(events(w.tenant(), "people.SalaryChanged")).hasSize(3);

        // salary history shows the generated version and where it comes from
        String history = body(mvc.perform(get("/api/v1/people/employments/" + emp + "/salary-records/history")
                .param("purpose", "Rà soát lương").with(as(w.hr()))).andExpect(status().isOk()));
        List<String> origins = JsonPath.read(history, "$[?(@.validFrom == '" + full + "' && @.knownTo == null)]"
                + ".autoOrigin");
        assertThat(origins).containsExactly("PROBATION_END");
        List<String> numbers = JsonPath.read(history, "$[?(@.autoOrigin == 'PROBATION_END')].originContractNo");
        assertThat(numbers).isNotEmpty().allSatisfy(n -> assertThat(n).isNotBlank());

        // the read API (Payroll's source of the probation end) follows the contract, not hr.employment
        LocalDate end = as(w.hr(), () -> directory.snapshot(emp, TODAY, null)).orElseThrow().employment()
                .probationEndDate();
        assertThat(end).isEqualTo(HIRE.plusDays(59));
    }

    @Test
    void anEarlyConfirmationMovesFullPayForward() throws Exception {
        World w = probationWorld("prob-pay-early");
        UUID emp = w.emp().employmentId();
        openingAt85(w, emp);
        LocalDate start = TODAY.minusDays(10);
        UUID contract = signedContract(w, emp, start, 60, 90);
        LocalDate agreedFull = start.plusDays(60);

        // split on the contract start (90 %, in force: published) and full pay from the agreed end (future)
        List<Map<String, Object>> line = line(emp);
        assertThat(line).extracting(r -> date(r.get("valid_from"))).containsExactly(HIRE, start, agreedFull);
        assertThat((BigDecimal) line.get(0).get("probation_pct")).isEqualByComparingTo("85");
        assertThat((BigDecimal) line.get(1).get("probation_pct")).isEqualByComparingTo("90");
        assertThat(line.get(2).get("probation_pct")).isNull();
        assertThat(events(w.tenant(), "people.SalaryChanged")).hasSize(2);

        // early end must be a PASS on or after the result date and before the agreed end
        String path = "/api/v1/people/contracts/" + contract + "/probation-result";
        postJson(w.hr(), path, """
                {"result":"PASS","resultDate":"%s","endsOn":"%s"}""".formatted(TODAY, agreedFull))
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-early-end"));
        postJson(w.hr(), path, """
                {"result":"PASS","resultDate":"%s","endsOn":"%s","signatoryName":"Lê Văn Giám"}"""
                .formatted(TODAY, TODAY))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.contract.probationEndDate").value(TODAY.toString()));
        assertThat(JsonPath.<String>read(events(w.tenant(), "people.ProbationCompleted").getLast(),
                "$.effectiveDate")).isEqualTo(TODAY.plusDays(1).toString());

        line = line(emp);
        assertThat(line).extracting(r -> date(r.get("valid_from")))
                .containsExactly(HIRE, start, TODAY.plusDays(1), agreedFull);
        assertThat((BigDecimal) line.get(1).get("probation_pct")).isEqualByComparingTo("90");
        assertThat(line.get(2).get("probation_pct")).isNull();
        assertThat(line.get(2).get("auto_origin")).isEqualTo("PROBATION_END");
        // full pay is issued by the PROBATION_RESULT decision
        UUID decision = ADMIN.queryForObject("select probation_result_decision_id from hr.contract where id = ?",
                UUID.class, contract);
        assertThat(line.get(2).get("decision_id")).isEqualTo(decision);
        // tomorrow's version is published by the daily job on its date
        assertThat(events(w.tenant(), "people.SalaryChanged")).hasSize(2);
        int published = as(w.hr(), () -> new TransactionTemplate(hrTx)
                .execute(s -> salaries.publishDueChanges(TODAY.plusDays(1), 7)));
        assertThat(published).isEqualTo(1);
        assertThat(JsonPath.<String>read(events(w.tenant(), "people.SalaryChanged").getLast(), "$.validFrom"))
                .isEqualTo(TODAY.plusDays(1).toString());
    }

    @Test
    void fullPayOfACancelledContractGoesBackToTheProbationPercentage() throws Exception {
        World w = probationWorld("prob-pay-cancel");
        Employee other = PPL.employee(w.tenant(), w.le(), w.unit(), "Phạm", "Cường", HIRE);
        UUID emp = other.employmentId();
        openingAt85(w, emp);
        LocalDate start = TODAY.minusDays(5);
        UUID contract = signedContract(w, emp, start, 30, 85);
        LocalDate full = start.plusDays(30);
        // the contract's % equals the salary's: no correction, only full pay from the day after the probation
        assertThat(line(emp)).extracting(r -> date(r.get("valid_from"))).containsExactly(HIRE, full);

        // the employment-end flow cancels signed contracts that had not started; here: by hand, then the sync
        ADMIN.update("update hr.contract set status = 'CANCELLED', version = version + 1 where id = ?", contract);
        ProbationPaySync.Outcome out = as(w.hr(), () -> new TransactionTemplate(hrTx).execute(s -> sync.sync(emp)));
        assertThat(out.corrected()).isEqualTo(1);
        List<Map<String, Object>> line = line(emp);
        assertThat(line).hasSize(2);
        assertThat((BigDecimal) line.get(1).get("probation_pct")).isEqualByComparingTo("85");
        assertThat(line.get(1).get("auto_origin")).isNull();
        assertThat(ADMIN.queryForObject("""
                select correction_reason from hr.salary_record where employment_id = ? and auto_origin = 'PROBATION_END'
                """, String.class, emp)).startsWith("PROBATION_CONTRACT_CANCELLED");
        // and again: nothing to do
        assertThat(as(w.hr(), () -> new TransactionTemplate(hrTx).execute(s -> sync.sync(emp))).changed()).isFalse();
    }
}
