package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.math.BigDecimal;
import java.nio.charset.StandardCharsets;
import java.time.LocalDate;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * PAY-P2-20 (BR-PAY-063/064): the PIT finalisation of the authorised employment counts the origin-month retro
 * recalculations of all the person's employments in the tenant when the employee transferred within the group (the
 * eligibility override), not only its own; without the group transfer only the legal entity's.
 */
class PitRetroGroupIT extends RunWorldSupport {

    int runs;

    /** A frozen (SUBMITTED) run of a legal entity with one origin-month recalculation of the employment. */
    void recalc(World w, UUID le, UUID person, UUID employment, String originMonth, String paymentMonth,
            String taxable, String tax) {
        UUID run = ADMIN.queryForObject("""
                insert into pay.payroll_run (tenant_id, run_no, pay_group_id, pay_period_id, legal_entity_id,
                       period_month, run_type, tax_month)
                values (?, ?, ?, ?, ?, cast(? as date), 'BONUS', cast(? as date)) returning id""", UUID.class,
                w.tenant(), "RG-" + (++runs), w.group(), period(w, JAN1), le, paymentMonth, paymentMonth);
        PitLedgerIT.submit(w.tenant(), run);
        ADMIN.update("""
                insert into pay.pit_retro_recalc (tenant_id, run_id, retro_case_id, employment_id, person_id,
                       legal_entity_id, origin_month, payment_month, residency, base_taxable_amount,
                       taxable_delta_amount, original_tax_amount, recalculated_tax_amount, tax_delta_amount)
                values (?, ?, ?, ?, ?, ?, cast(? as date), cast(? as date), 'RESIDENT', 0, ?, 0, ?, ?)""",
                w.tenant(), run, Ids.newId(), employment, person, le, originMonth, paymentMonth,
                new BigDecimal(taxable), new BigDecimal(tax), new BigDecimal(tax));
    }

    long taxable(TestUser cb, World w, UUID employment) throws Exception {
        String body = mvc.perform(post("/api/v1/payroll/pit/finalisations/calculate")
                        .param("legalEntityId", w.le().toString()).param("taxYear", "2027").with(as(cb)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
        return PitFinalisationIT.amount(PitFinalisationIT.line(body, employment), "taxable");
    }

    @Test
    void aGroupTransferCountsTheRetroOfTheEarlierEmployment() throws Exception {
        World w = world("pay-pit-retro-group");
        Emp now = w.emp();
        UUID le2 = ADMIN.queryForObject("""
                select id from core.legal_entity where tenant_id = ? and id <> ? order by code limit 1""", UUID.class,
                w.tenant(), w.le());
        UUID old = Ids.newId();
        LocalDate jan = LocalDate.of(2027, 1, 1);
        in(w.pay(), () -> events.publishEvent(new EmployeeHired(w.tenant(), le2, now.person(), old, jan, false,
                "NEW", "OLD-" + now.no(), "Nguyễn Văn Truy", jan, null, null, "EMPLOYEE", null, null, null, null,
                null, null, null, null, null, null, List.of())));
        ADMIN.update("update core.legal_entity_version set tax_authority_code = '10101' where legal_entity_id = ?",
                w.le());
        UUID role = FIX.role(w.tenant(), "PAY_QTT_G", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_VIEW);
        TestUser cb = FIX.user(w.tenant(), "qtt-g-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(cb, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        // retro taxed in its origin month: February at LE2 (earlier employment), August at LE1
        recalc(w, le2, now.person(), old, "2027-02-01", "2027-03-01", "5000000", "500000");
        recalc(w, w.le(), now.person(), now.employment(), "2027-08-01", "2027-09-01", "1000000", "100000");
        UUID auth = ADMIN.queryForObject("""
                insert into pay.pit_finalisation_auth (tenant_id, employment_id, person_id, legal_entity_id, tax_year,
                       is_eligible, as_of_date, status, signed_at, signed_via)
                values (?, ?, ?, ?, 2027, true, '2028-01-15', 'AUTHORISED', now(), 'ESS') returning id""", UUID.class,
                w.tenant(), now.employment(), now.person(), w.le());

        // no group transfer accepted: the legal entity's own retro only
        assertThat(taxable(cb, w, now.employment())).isEqualTo(1_000_000L);

        // group transfer (eligibility override): the earlier employment's retro is counted too
        ADMIN.update("""
                update pay.pit_finalisation_auth set eligibility_override = true,
                       override_note = 'Điều chuyển trong tập đoàn' where id = ?""", auth);
        assertThat(taxable(cb, w, now.employment())).isEqualTo(6_000_000L);
    }
}
