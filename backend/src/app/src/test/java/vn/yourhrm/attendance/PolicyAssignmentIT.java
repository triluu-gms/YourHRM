package vn.yourhrm.attendance;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.delete;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.UUID;
import org.hamcrest.Matchers;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.id.Ids;

/** Effective-dated policy sets and their precedence (BR-ATT-083). */
class PolicyAssignmentIT extends PolicyOvertimeP2Support {

    static final String TOL = """
            {"late":{"graceMin":%d,"mode":"MINUTES"},"early":{"graceMin":0}}""";

    @Test
    void theMostSpecificAssignmentInForceWins() throws Exception {
        World w = world("att-pol-prec");
        Emp e = employee(w);
        Emp other = employee(w, Ids.newId(), w.le(), w.unit().id(), "WORKER");

        UUID tenantSet = policySet(w, "TOLERANCE", "T0", TOL.formatted(0));
        UUID leSet = policySet(w, "TOLERANCE", "T5", TOL.formatted(5));
        UUID groupSet = policySet(w, "TOLERANCE", "T10", TOL.formatted(10));
        UUID personSet = policySet(w, "TOLERANCE", "T15", TOL.formatted(15));

        // the rules are stored in canonical form (defaults filled in, enums upper-cased)
        mvc.perform(get(BASE + "/policy-sets/" + leSet).with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.rules.late.graceMin").value(5))
                .andExpect(jsonPath("$.rules.late.deductGrace").value(true))
                .andExpect(jsonPath("$.rules.early.mode").value("MINUTES"));

        assign(w, "TOLERANCE", tenantSet, "\"targetType\":\"TENANT\"", "2027-01-01", null)
                .andExpect(status().isCreated());
        assign(w, "TOLERANCE", leSet, "\"targetType\":\"LEGAL_ENTITY\",\"legalEntityId\":\"" + w.le() + "\"",
                "2027-03-01", null).andExpect(status().isCreated());
        assign(w, "TOLERANCE", groupSet, "\"targetType\":\"EMPLOYEE_GROUP\",\"employeeGroup\":\"STAFF\"",
                "2027-06-01", "2027-07-01").andExpect(status().isCreated());
        UUID personal = id(assign(w, "TOLERANCE", personSet,
                "\"targetType\":\"EMPLOYMENT\",\"employmentId\":\"" + e.employment() + "\"", "2027-06-15", null)
                .andExpect(status().isCreated()), "$.id");

        expect(w, e, "2027-02-01", "T0");
        expect(w, e, "2027-03-01", "T5");
        expect(w, e, "2027-06-01", "T10");
        expect(w, e, "2027-06-20", "T15");
        expect(w, other, "2027-06-20", "T5");        // another group, no personal row
        expect(w, other, "2027-02-01", "T0");

        // a second set for the same target and kind in an overlapping period is refused
        assign(w, "TOLERANCE", tenantSet, "\"targetType\":\"EMPLOYEE_GROUP\",\"employeeGroup\":\"STAFF\"",
                "2027-06-20", null).andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("policy-assignment-overlap"));
        // a target with the wrong keys or a set of another kind is refused
        assign(w, "TOLERANCE", tenantSet, "\"targetType\":\"ORG_UNIT\"", "2027-01-01", null)
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-target"));
        UUID det = policySet(w, "OT_DETECTION", "D1", "{\"mode\":\"confirm\"}");
        assign(w, "TOLERANCE", det, "\"targetType\":\"TENANT\"", "2028-01-01", null)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("policy-kind-mismatch"));

        // an assignment in force is ended, not removed; a future one can be removed
        postJson(w.admin(), "/policy-assignments/" + personal + "/end", "{\"validTo\":\"2027-06-25\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.validTo").value("2027-06-25"));
        expect(w, e, "2027-06-25", "T10");
        mvc.perform(delete(BASE + "/policy-assignments/" + personal).with(as(w.admin())))
                .andExpect(status().isNoContent());
        expect(w, e, "2027-06-20", "T10");
        UUID started = id(assign(w, "TOLERANCE", personSet,
                "\"targetType\":\"EMPLOYMENT\",\"employmentId\":\"" + other.employment() + "\"", "2026-12-01", null)
                .andExpect(status().isCreated()), "$.id");
        mvc.perform(delete(BASE + "/policy-assignments/" + started).with(as(w.admin())))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("policy-assignment-started"));
        expect(w, other, "2027-06-20", "T15");

        // an inactive set is not resolved: the next target applies
        putJson(w.admin(), "/policy-sets/" + groupSet, "{\"status\":\"INACTIVE\"}").andExpect(status().isOk());
        expect(w, e, "2027-06-10", "T5");
    }

    @Test
    void invalidRulesAreRefusedWithTheField() throws Exception {
        World w = world("att-pol-rules");
        postJson(w.admin(), "/policy-sets", """
                {"policyKind":"TOLERANCE","code":"BAD","nameVi":"x","rules":{"late":{"mode":"BLOCK"}}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("invalid-policy-rules"))
                .andExpect(jsonPath("$.field").value("late.blockMin"));
        postJson(w.admin(), "/policy-sets", """
                {"policyKind":"TOIL","code":"BAD","nameVi":"x","rules":{"categoryRatios":{"OT-XX":1.5}}}""")
                .andExpect(status().isUnprocessableContent());
        postJson(w.admin(), "/policy-sets", """
                {"policyKind":"OT_DETECTION","code":"AUTO","nameVi":"x","rules":{"mode":"AUTO"}}""")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.field").value("autoApproveMaxMin"));
        policySet(w, "TOIL", "TOIL1", "{\"ratio\":1.5,\"expiryMonths\":6}");
        mvc.perform(get(BASE + "/policy-sets").param("kind", "TOIL").with(as(w.admin())))
                .andExpect(jsonPath("$[0].rules.ratio").value(1.5))
                .andExpect(jsonPath("$[0].rules.expiryAction").value("PAY"))
                .andExpect(jsonPath("$[0].rules.minutesPerDay").value(480))
                .andExpect(jsonPath("$", Matchers.hasSize(1)));
    }

    void expect(World w, Emp e, String date, String code) throws Exception {
        mvc.perform(get(BASE + "/employments/" + e.employment() + "/policies").param("date", date)
                        .with(as(w.admin())))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.sets.TOLERANCE.code").value(code));
    }
}
