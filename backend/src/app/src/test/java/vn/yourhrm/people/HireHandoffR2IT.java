package vn.yourhrm.people;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.people.api.HireHandoffSource;
import vn.yourhrm.shared.common.bus.BusConsumer;
import vn.yourhrm.shared.common.bus.BusEvent;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.TestHireHandoffSource;

/**
 * P2C round 2 (R2-Dev4), People side of the Recruitment hand-off: the Bank group creates the primary salary account
 * on accept or is skipped with {@code handoff-bank-skipped} (PPL-P2C-13); no account number in events, audit or the
 * response.
 */
class HireHandoffR2IT extends EmploymentTestSupport {

    static final String BANK = "R2HB";
    static final String ACCOUNT = "0071000123456";

    @Autowired
    List<BusConsumer> consumers;
    @Autowired
    TestHireHandoffSource source;

    @BeforeAll
    static void banks() {
        ADMIN.update("insert into core.bank (bank_code, short_name, name_vi) values (?, ?, ?) on conflict do nothing",
                BANK, "Ngân hàng " + BANK, "Ngân hàng thử " + BANK);
    }

    void deliver(World w, String type, String payload) throws Exception {
        TenantContext.callWith(new TenantContext(w.tenant(), null, null, "bus", null), () -> {
            consumers.stream().filter(c -> c.name().equals("people.RecHireHandoff")).findFirst().orElseThrow()
                    .handle(new BusEvent(Ids.newId(), type, 1, "rec", w.tenant(), w.le(), "hire_handoff", null,
                            Instant.now(), null, null, false, false, payload));
            return null;
        });
    }

    UUID received(World w, LocalDate start) throws Exception {
        UUID hireId = Ids.newId();
        deliver(w, "rec.CandidateHired", HireHandoffIT.candidateHired(w, hireId, start)
                .replace("[\"PERSON_P3\",\"COMPENSATION\"]", "[\"PERSON_P3\",\"BANK\",\"COMPENSATION\"]"));
        return hireId;
    }

    void stub(UUID hireId, String nationalId, HireHandoffSource.Bank bank) {
        source.stub(new HireHandoffSource.Package(hireId, null, null, "CCCD", nationalId, null, null,
                new HireHandoffSource.Compensation("GROSS", new BigDecimal("15000000"), null, "VND", null, null),
                bank));
    }

    static final String ACCEPT = "{\"acknowledgeWarnings\":true,\"signatoryName\":\"Giám đốc\",\"signatoryTitle\":\"Giám đốc\"}";

    @Test
    void theBankGroupBecomesThePrimarySalaryAccountWithoutLeakingTheNumber() throws Exception {
        World w = employmentWorld("r2h-bank");
        PersonTestData.codes(ADMIN, w.tenant());
        LocalDate start = TODAY.plusDays(15);
        UUID hireId = received(w, start);
        stub(hireId, "001196000411", new HireHandoffSource.Bank(BANK, "Hà Nội", ACCOUNT, "PHAM THI HOA"));

        var r = postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept", ACCEPT)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.packagePulled").value(true))
                .andExpect(jsonPath("$.bankCreated").value(true))
                .andExpect(jsonPath("$.warnings").isEmpty());
        assertThat(body(r)).doesNotContain(ACCOUNT);
        UUID person = UUID.fromString(read(r, "$.hire.personId"));
        var account = ADMIN.queryForMap("""
                select bank_code, split_type, status, valid_from, account_no_last4, account_no_enc
                  from hr.bank_account where tenant_id = ? and person_id = ?""", w.tenant(), person);
        assertThat(account).containsEntry("bank_code", BANK).containsEntry("split_type", "REMAINDER")
                .containsEntry("status", "ACTIVE").containsEntry("account_no_last4", "3456");
        assertThat(account.get("valid_from").toString()).isEqualTo(start.toString());
        assertThat(new String((byte[]) account.get("account_no_enc"), StandardCharsets.ISO_8859_1))
                .doesNotContain(ACCOUNT);

        assertThat(events(w.tenant(), "people.BankAccountChanged")).hasSize(1)
                .allSatisfy(e -> assertThat(e).doesNotContain(ACCOUNT));
        assertThat(events(w.tenant(), "people.HireHandoffProcessed"))
                .allSatisfy(e -> assertThat(e).doesNotContain(ACCOUNT));
        String audit = ADMIN.queryForObject("""
                select change::text from audit.audit_event where tenant_id = ? and action = 'ACCEPT_HIRE_HANDOFF'
                   and object_id = ?""", String.class, w.tenant(), hireId);
        assertThat(audit).contains("\"bankCreated\": \"true\"").doesNotContain(ACCOUNT);
    }

    @Test
    void anInvalidBankGroupIsSkippedWithAWarningAndTheHireStillSucceeds() throws Exception {
        World w = employmentWorld("r2h-bank-skip");
        PersonTestData.codes(ADMIN, w.tenant());
        UUID hireId = received(w, TODAY.plusDays(15));
        stub(hireId, "001196000412", new HireHandoffSource.Bank("NOPE", null, ACCOUNT, "PHAM THI HOA"));

        var r = postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept", ACCEPT)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handoff.status").value("PROCESSED"))
                .andExpect(jsonPath("$.bankCreated").value(false))
                .andExpect(jsonPath("$.warnings[0].code").value("handoff-bank-skipped"))
                .andExpect(jsonPath("$.warnings[0].reason").value("unknown-bank"));
        assertThat(body(r)).doesNotContain(ACCOUNT);
        UUID person = UUID.fromString(read(r, "$.hire.personId"));
        assertThat(count("select count(*) from hr.bank_account where person_id = ?", person)).isZero();
        assertThat(ADMIN.queryForObject("""
                select change ->> 'bankCreated' from audit.audit_event where tenant_id = ?
                   and action = 'ACCEPT_HIRE_HANDOFF' and object_id = ?""", String.class, w.tenant(), hireId))
                .isEqualTo("false");

        // the Bank group listed but not returned: skipped as missing
        UUID missing = received(w, TODAY.plusDays(16));
        stub(missing, "001196000413", null);
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + missing + "/accept", ACCEPT)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.warnings[0].reason").value("missing"));
    }

    @Test
    void anUnknownHandoffCodeNamesItsFieldAndHrOverridesIt() throws Exception {
        World w = employmentWorld("r2h-codes");
        PersonTestData.codes(ADMIN, w.tenant());
        UUID hireId = Ids.newId();
        deliver(w, "rec.CandidateHired", HireHandoffIT.candidateHired(w, hireId, TODAY.plusDays(15))
                .replace("\"genderCode\":\"F\"", "\"genderCode\":\"FEMALE_REC\"")
                .replace("\"nationalityCode\":\"VN\"", "\"nationalityCode\":\"Q1\""));
        stub(hireId, "001196000414", null);

        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept", ACCEPT)
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("unknown-code"))
                .andExpect(jsonPath("$.field").value("person.genderCode"))
                .andExpect(jsonPath("$.fields[0]").value("person.genderCode"));
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept",
                ACCEPT.replace("{", "{\"genderCode\":\"F\","))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.field").value("person.nationalityCode"));
        var r = postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept",
                ACCEPT.replace("{", "{\"genderCode\":\"F\",\"nationalityCode\":\"VN\","))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.handoff.status").value("PROCESSED"));
        UUID person = UUID.fromString(read(r, "$.hire.personId"));
        assertThat(ADMIN.queryForObject("select gender_code || ':' || nationality_code from hr.person where id = ?",
                String.class, person)).isEqualTo("F:VN");
    }

    @Test
    void aWithdrawalAfterProcessingNotifiesHrAndTheReviewClosesOnlyWithANote() throws Exception {
        World w = employmentWorld("r2h-review");
        PersonTestData.codes(ADMIN, w.tenant());
        UUID hireId = received(w, TODAY.plusDays(15));
        stub(hireId, "001196000415", null);
        var r = postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/accept", ACCEPT)
                .andExpect(status().isOk());
        UUID employment = UUID.fromString(read(r, "$.hire.employmentId"));

        // no review open yet
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/review-done", "{\"resolution\":\"x\"}")
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("handoff-no-review"));

        deliver(w, "rec.HireWithdrawn", """
                {"hireId":"%s","employmentId":"%s","reasonCode":"CANDIDATE_RENEGED"}""".formatted(hireId, employment));
        assertThat(ADMIN.queryForObject("select status || ':' || needs_review from hr.hire_handoff where id = ?",
                String.class, hireId)).isEqualTo("PROCESSED:true");
        assertThat(ADMIN.queryForObject("""
                select count(*) from core.notification where tenant_id = ? and event_code = 'hr.HireHandoffNeedsReview'
                   and recipient_user_id = ?""", Long.class, w.tenant(), w.hr().userId())).isPositive();
        // the pre-hire is not cancelled by itself
        assertThat(ADMIN.queryForObject("select status from hr.employment where id = ?", String.class, employment))
                .isNotEqualTo("CANCELLED");

        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/review-done", "{}")
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("resolution-note-required"));
        postJson(w.hr(), "/api/v1/people/hire-handoffs/" + hireId + "/review-done",
                "{\"resolution\":\"Đã hủy tuyển (ứng viên không nhận việc)\"}")
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.needsReview").value(false))
                .andExpect(jsonPath("$.reviewResolution").value("Đã hủy tuyển (ứng viên không nhận việc)"));
        assertThat(ADMIN.queryForObject("""
                select change ->> 'resolution' from audit.audit_event where tenant_id = ?
                   and action = 'RESOLVE_HIRE_HANDOFF_REVIEW' and object_id = ?""", String.class, w.tenant(), hireId))
                .isEqualTo("Đã hủy tuyển (ứng viên không nhận việc)");
    }
}
