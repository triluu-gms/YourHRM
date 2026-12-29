package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.put;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * BR-PAY-080 (Payroll P2 Dev2): the configurable blockers of the payroll close. Nothing configured closes as in P1; a
 * BLOCK rule that fires refuses the close (409 {@code close-blocked}, the attempt logged anyway); a legal entity's
 * own row wins over the tenant row; a WARN rule lets the run close and is logged.
 */
class CloseBlockIT extends RunWorldSupport {

    static final String RULES = "/api/v1/payroll/close-rules";

    /** A close-rule administrator (a fresh user: the pay officer's grants are already cached by the world setup). */
    TestUser grant(World w) {
        UUID role = FIX.role(w.tenant(), "PAY_CLOSE", false, PayrollPermissions.CLOSE_RULE_VIEW,
                PayrollPermissions.CLOSE_RULE_UPDATE, PayrollPermissions.RUN_VIEW);
        TestUser admin = FIX.user(w.tenant(), "pay-close-" + w.tenant() + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        return admin;
    }

    UUID paidRun(World w) throws Exception {
        closeAttendance(w, JAN1, 26, null);
        UUID run = run(w, JAN1, "REGULAR");
        approve(w, run);
        postJson(w.pay(), BASE + "/" + run + "/paid", "{}").andExpect(status().isOk());
        return run;
    }

    @Test
    void aBlockRuleRefusesTheCloseAndALegalEntityWarnLetsItThrough() throws Exception {
        World w = world("pay-close-block");
        TestUser rules = grant(w);
        UUID run = paidRun(w);

        mvc.perform(get(RULES + "/catalogue").with(as(rules))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].code").value("BANK_FILE_MISSING"))
                .andExpect(jsonPath("$[0].suggestedLevel").value("BLOCK"));
        mvc.perform(get(RULES + "/runs/" + run + "/preview").with(as(rules))).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("PASSED"))
                .andExpect(jsonPath("$.findings").isEmpty());

        send(rules, put(RULES), "{\"ruleCode\":\"bank_file_missing\",\"level\":\"BLOCK\"}")
                .andExpect(status().isOk()).andExpect(jsonPath("$.code").value("BANK_FILE_MISSING"));
        send(rules, put(RULES), "{\"ruleCode\":\"UNRESOLVED_EXCEPTIONS\",\"level\":\"WARN\",\"maxCount\":5}")
                .andExpect(status().isOk());
        send(rules, put(RULES), "{\"ruleCode\":\"NOPE\",\"level\":\"WARN\"}")
                .andExpect(status().isUnprocessableContent()).andExpect(jsonPath("$.code").value("invalid-close-rule"));
        mvc.perform(get(RULES + "/runs/" + run + "/preview").with(as(rules))).andExpect(status().isOk())
                .andExpect(jsonPath("$.outcome").value("BLOCKED"))
                .andExpect(jsonPath("$.findings[?(@.code=='BANK_FILE_MISSING')].fired").value(true))
                .andExpect(jsonPath("$.findings[?(@.code=='UNRESOLVED_EXCEPTIONS')].fired").value(false));

        postJson(w.pay(), BASE + "/" + run + "/close", "").andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("close-blocked"))
                .andExpect(jsonPath("$.blockers[0]").value("BANK_FILE_MISSING"));
        assertThat(PayrollRunIT.runStatus(run)).isEqualTo("PAID");

        // the legal entity relaxes the rule to a warning: the run closes, both attempts are logged
        send(rules, put(RULES), """
                {"legalEntityId":"%s","ruleCode":"BANK_FILE_MISSING","level":"WARN"}""".formatted(w.le()))
                .andExpect(status().isOk()).andExpect(jsonPath("$.legalEntityId").value(w.le().toString()));
        postJson(w.pay(), BASE + "/" + run + "/close", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));
        mvc.perform(get(RULES + "/runs/" + run + "/checks").with(as(rules))).andExpect(status().isOk())
                .andExpect(jsonPath("$[0].outcome").value("WARNED"))
                .andExpect(jsonPath("$[1].outcome").value("BLOCKED"))
                .andExpect(jsonPath("$[1].findings[0].code").value("BANK_FILE_MISSING"));
        mvc.perform(get(RULES).with(as(rules))).andExpect(status().isOk())
                .andExpect(jsonPath("$.length()").value(3));
    }

    @Test
    void withoutRulesAPaidRunClosesAsBefore() throws Exception {
        World w = world("pay-close-none");
        UUID run = paidRun(w);
        postJson(w.pay(), BASE + "/" + run + "/close", "").andExpect(status().isOk())
                .andExpect(jsonPath("$.status").value("CLOSED"));
        assertThat(ADMIN.queryForObject("select count(*) from pay.close_block_check where run_id = ?", Integer.class,
                run)).isZero();
    }
}
