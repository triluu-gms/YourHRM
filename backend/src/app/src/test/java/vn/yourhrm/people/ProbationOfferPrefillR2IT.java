package vn.yourhrm.people;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.id.Ids;

/**
 * PPL-P2C-20 (R2-Dev4): the contract promised after the probation on the offer (carried by rec.CandidateHired into
 * {@code hr.hire_handoff.assignment}) is the first prefill source of the probation-result draft.
 */
class ProbationOfferPrefillR2IT extends ContractTestBase {

    @Test
    void theOffersPostProbationContractPrefillsTheDraft() throws Exception {
        World w = world("r2-p20-draft");
        LocalDate today = LocalDate.now();
        LocalDate end = today.plusDays(30);
        UUID p = signedContract(w, w.emp().employmentId(), "{\"contractTypeCode\":\"PROBATION\",\"startDate\":\""
                + today.minusDays(20) + "\",\"endDate\":\"" + end + "\",\"probationLevelCode\":\"COLLEGE_OR_ABOVE\","
                + "\"signatoryName\":\"Lê Văn Giám\",\"signatoryTitle\":\"Giám đốc\"}");
        ADMIN.update("""
                insert into hr.hire_handoff (tenant_id, id, legal_entity_id, assignment, status, employment_id,
                       processed_at)
                values (?, ?, ?, cast(? as jsonb), 'PROCESSED', ?, now())""", w.tenant(), Ids.newId(), w.le(),
                "{\"contractTypeCode\":\"PROBATION\",\"probationDays\":50,\"postProbationContractTypeCode\":"
                        + "\"DEFINITE\",\"postProbationTermMonths\":24}", w.emp().employmentId());
        mvc.perform(get("/api/v1/people/contracts/" + p + "/probation-result/draft").with(as(w.hr())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.nextContractSource").value("RECRUITMENT"))
                .andExpect(jsonPath("$.nextContract.contractTypeCode").value("DEFINITE"))
                .andExpect(jsonPath("$.nextContract.endDate").value(end.plusDays(1).plusMonths(24).minusDays(1)
                        .toString()));
    }
}
