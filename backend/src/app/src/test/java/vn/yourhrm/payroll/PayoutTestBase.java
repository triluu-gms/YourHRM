package vn.yourhrm.payroll;

import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.PeopleFixtures;
import vn.yourhrm.support.PeopleFixtures.Employee;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.OrgUnit;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * An APPROVED payroll run of January 2027 with real People persons and salary bank accounts, and a payer account in
 * Core, for the pay-out and security stories (US-PAY-100..114). The run's results are written straight into
 * {@code pay.run_employee} / {@code pay.result_line} while it is CALCULATED (run orchestration is EP-PAY-04), then the
 * run is moved to SUBMITTED and APPROVED.
 *
 * <p>Employees: A (bank {@code payBank}, same bank as the payer, net 17,500,000), B (bank {@code otherBank}, net
 * 13,425,000) and C (no salary account, net 8,950,000).
 */
abstract class PayoutTestBase extends IntegrationTest {

    static final PeopleFixtures PPL = new PeopleFixtures(ADMIN, FIX);
    static final LocalDate JAN1 = LocalDate.of(2027, 1, 1);
    static final LocalDate JAN31 = LocalDate.of(2027, 1, 31);
    static final LocalDate JAN = JAN1;

    /** One employee of the run: results per component code. */
    record Emp(String no, Employee employee, UUID runEmployeeId, UUID costCentre, Map<String, BigDecimal> lines) {
    }

    record World(UUID tenant, String suffix, UUID le, UUID le2, UUID group, UUID period, UUID run, String payBank,
            String otherBank, UUID payerAccount, TestUser pay, TestUser otherLe, TestUser owner, TestUser hr,
            TestUser approver, List<Emp> emps) {
    }

    static final String[] PAY_PERMS = {PayrollPermissions.RUN_VIEW, PayrollPermissions.RUN_PAY,
            PayrollPermissions.BANKFILE_VIEW, PayrollPermissions.BANKFILE_UPDATE, PayrollPermissions.BANKFILE_GENERATE,
            PayrollPermissions.GL_VIEW, PayrollPermissions.GL_UPDATE, PayrollPermissions.GL_EXPORT,
            PayrollPermissions.PAYGROUP_VIEW, PayrollPermissions.PAYGROUP_UPDATE};

    ResultActions postJson(TestUser u, String path, String json) throws Exception {
        return mvc.perform(post(path).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(json == null ? ""
                : json));
    }

    /** A CSV bank file template of the payer bank ({@code scope} SAME_BANK | INTERBANK | BOTH). */
    String template(World w, String code, String scope) throws Exception {
        String body = postJson(w.pay(), "/api/v1/payroll/bank-file-templates", """
                {"code":"%s","bankCode":"%s","name":"Lương","fileFormat":"CSV","transferScope":"%s",
                 "layout":{"diacritics":false,"header":[{"name":"TK chi","source":"PAYER_ACCOUNT_NO"},
                   {"name":"Tong","source":"TOTAL_AMOUNT"}],
                   "detail":[{"name":"STT","source":"LINE_NO"},{"name":"TK","source":"ACCOUNT_NO"},
                   {"name":"NH","source":"BANK_CODE"},{"name":"Ten","source":"PAYEE_NAME"},
                   {"name":"Tien","source":"AMOUNT"},{"name":"Loai","source":"TRANSFER_TYPE"}]}}"""
                .formatted(code, w.payBank(), scope)).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        return JsonPath.read(body, "$.id");
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        String payBank = "PB" + suffix.substring(0, 6).toUpperCase();
        String otherBank = "PC" + suffix.substring(0, 6).toUpperCase();
        for (String b : List.of(payBank, otherBank)) {
            ADMIN.update("insert into core.bank (bank_code, short_name, name_vi) values (?, ?, ?) on conflict do"
                    + " nothing", b, "Bank " + b, "Ngân hàng " + b);
        }
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID le2 = FIX.legalEntity(tenant, "LE2");
        TestUser owner = FIX.owner(tenant);
        UUID payRole = FIX.role(tenant, "PAY_OUT", false, PAY_PERMS);
        TestUser pay = FIX.user(tenant, "payout-" + suffix + "@test.local");
        TestUser otherLe = FIX.user(tenant, "payout-le2-" + suffix + "@test.local");
        FIX.assign(pay, payRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(otherLe, payRole, "LEGAL_ENTITY", List.of(le2), true, TestFixtures.EPOCH, null);

        // the payer account of the legal entity (Core, encrypted)
        String acc = postJson(owner, "/api/v1/core/legal-entities/" + le + "/bank-accounts", """
                {"bankCode":"%s","accountNo":"0011000999888","accountName":"CONG TY MAU",
                 "purpose":"SALARY","isDefault":true}""".formatted(payBank))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID payerAccount = UUID.fromString(JsonPath.read(acc, "$.id"));

        UUID group = ADMIN.queryForObject("""
                insert into pay.pay_group (tenant_id, code, name, legal_entity_id, pay_day, std_day_method,
                       std_day_value, payer_bank_account_id)
                values (?, 'OUT', 'Văn phòng', ?, 5, 'FIXED_DAYS', 26, ?) returning id""", UUID.class, tenant, le,
                payerAccount);
        UUID period = RunFixtures.period(ADMIN, tenant, group, JAN1, JAN31);

        // People: three employees, A and B with an approved salary account
        PPL.numberSeries(tenant);
        OrgUnit unit = FIX.orgUnit(tenant, "U1", null, le, null, TestFixtures.EPOCH, null);
        List<String> codes = new ArrayList<>(FIX.allCorePermissions());
        codes.addAll(PPL.allHrPermissions());
        UUID hrRole = FIX.role(tenant, "HR_ADMIN", false, codes.toArray(String[]::new));
        TestUser approver = FIX.user(tenant, "payout-approver-" + suffix + "@test.local");
        FIX.assign(approver, hrRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TestUser hr = PPL.hrAdmin(tenant);
        Employee a = PPL.employee(tenant, le, unit, "Nguyễn", "Ánh", LocalDate.of(2025, 1, 1));
        Employee b = PPL.employee(tenant, le, unit, "Trần", "Bình", LocalDate.of(2025, 1, 1));
        Employee c = PPL.employee(tenant, le, unit, "Lê", "Cường", LocalDate.of(2025, 1, 1));
        bankAccount(hr, approver, a.personId(), payBank, "0071000123456", "NGUYEN ANH");
        bankAccount(hr, approver, b.personId(), otherBank, "1903000222333", "TRAN BINH");

        // the run, its results, then SUBMITTED and APPROVED
        UUID run = RunFixtures.run(ADMIN, tenant, group, period, le, "CALCULATED");
        List<Emp> emps = new ArrayList<>();
        emps.add(result(tenant, le, run, unit.id(), "A-" + suffix, a, "20000000", "2100000", "400000", "4300000",
                "400000"));
        emps.add(result(tenant, le, run, unit.id(), "B-" + suffix, b, "15000000", "1575000", "0", "3225000",
                "300000"));
        emps.add(result(tenant, le, run, unit.id(), "C-" + suffix, c, "10000000", "1050000", "0", "2150000",
                "200000"));
        ADMIN.update("update pay.payroll_run set status = 'SUBMITTED', submitted_at = now() where id = ?", run);
        ADMIN.update("update pay.payroll_run set status = 'APPROVED', approved_at = now() where id = ?", run);
        return new World(tenant, suffix, le, le2, group, period, run, payBank, otherBank, payerAccount, pay, otherLe,
                owner, hr, approver, emps);
    }

    void bankAccount(TestUser hr, TestUser approver, UUID person, String bank, String no, String holder)
            throws Exception {
        String body = postJson(hr, "/api/v1/people/persons/" + person + "/bank-accounts", """
                {"bankCode":"%s","accountNo":"%s","holderName":"%s","splitType":"REMAINDER","validFrom":"2026-01-01"}
                """.formatted(bank, no, holder)).andExpect(status().isCreated()).andReturn().getResponse()
                .getContentAsString();
        UUID id = UUID.fromString(JsonPath.read(body, "$.account.id"));
        UUID task = ADMIN.queryForObject("""
                select t.id from core.workflow_task t
                  join core.workflow_instance i on i.tenant_id = t.tenant_id and i.id = t.workflow_instance_id
                 where i.subject_id = ? and t.status = 'PENDING'""", UUID.class, id);
        mvc.perform(post("/api/v1/core/workflow/tasks/" + task + "/actions").with(as(approver))
                        .contentType(MediaType.APPLICATION_JSON).content("{\"action\":\"APPROVE\",\"comment\":\"ok\"}"))
                .andExpect(status().isNoContent());
    }

    /** One employee's results: gross = base, net = base - SI_EE - PIT. */
    static Emp result(UUID tenant, UUID le, UUID run, UUID orgUnit, String no, Employee e, String base,
            String siEe, String pit, String siEr, String tuEr) {
        ADMIN.update("""
                insert into pay.employee_pay_profile (tenant_id, employment_id, person_id, legal_entity_id, org_unit_id,
                       employee_no, full_name, employment_status, hire_date)
                values (?, ?, ?, ?, ?, ?, ?, 'ACTIVE', '2025-01-01')""", tenant, e.employmentId(), e.personId(), le,
                orgUnit, no, "Nhân viên " + no);
        return result(tenant, le, run, orgUnit, JAN, no, e, base, siEe, pit, siEr, tuEr);
    }

    /** The results of an employee whose pay profile exists, in the run of {@code month}. */
    static Emp result(UUID tenant, UUID le, UUID run, UUID orgUnit, LocalDate month, String no, Employee e,
            String base, String siEe, String pit, String siEr, String tuEr) {
        Map<String, BigDecimal> lines = new LinkedHashMap<>();
        BigDecimal net = new BigDecimal(base).subtract(new BigDecimal(siEe)).subtract(new BigDecimal(pit));
        lines.put("BASE_SALARY", new BigDecimal(base));
        lines.put("SI_EE", new BigDecimal(siEe));
        lines.put("PIT", new BigDecimal(pit));
        lines.put("SI_ER", new BigDecimal(siEr));
        lines.put("TU_ER", new BigDecimal(tuEr));
        lines.put("NET_PAY", net);
        UUID snapshot = ADMIN.queryForObject("""
                insert into pay.run_input_snapshot (tenant_id, period_month, run_id, employment_id, calc_seq, payload,
                       payload_sha256, source_versions)
                values (?, ?, ?, ?, 1, '{}', ?, '{}') returning id""", UUID.class, tenant, month, run, e.employmentId(),
                "0".repeat(64));
        UUID costCentre = Ids.newId();
        UUID re = ADMIN.queryForObject("""
                insert into pay.run_employee (tenant_id, run_id, employment_id, person_id, legal_entity_id, org_unit_id,
                       cost_centre_id, period_month, chunk_no, calc_seq, input_snapshot_id, gross_amount,
                       taxable_income_amount, si_ee_amount, si_er_amount, pit_amount, net_amount, employer_cost_amount)
                values (?, ?, ?, ?, ?, ?, ?, ?, 1, 1, ?, ?, ?, ?, ?, ?, ?, ?) returning id""", UUID.class, tenant, run,
                e.employmentId(), e.personId(), le, orgUnit, costCentre, month, snapshot, new BigDecimal(base),
                new BigDecimal(base), new BigDecimal(siEe), new BigDecimal(siEr), new BigDecimal(pit), net,
                new BigDecimal(base).add(new BigDecimal(siEr)));
        Map<String, String[]> kinds = Map.of("BASE_SALARY", new String[] {"EARNING", "EARNING"},
                "SI_EE", new String[] {"DEDUCTION", "EMPLOYEE_CONTRIBUTION"},
                "PIT", new String[] {"DEDUCTION", "TAX"},
                "SI_ER", new String[] {"EMPLOYER_CONTRIBUTION", "EMPLOYER_CONTRIBUTION"},
                "TU_ER", new String[] {"EMPLOYER_CONTRIBUTION", "EMPLOYER_CONTRIBUTION"},
                "NET_PAY", new String[] {"INFORMATION", "NET"});
        int seq = 0;
        for (Map.Entry<String, BigDecimal> l : lines.entrySet()) {
            String[] k = kinds.get(l.getKey());
            ADMIN.update("""
                    insert into pay.salary_component (tenant_id, code, name, component_type, is_system)
                    values (?, ?, ?, ?, true) on conflict (tenant_id, code) do nothing""", tenant, l.getKey(),
                    l.getKey(), k[0]);
            UUID component = ADMIN.queryForObject("""
                    select id from pay.salary_component where tenant_id = ? and code = ?""", UUID.class, tenant,
                    l.getKey());
            ADMIN.update("""
                    insert into pay.result_line (tenant_id, period_month, run_id, run_employee_id, employment_id,
                           component_id, component_code, line_seq, amount, amount_unrounded, source_ref)
                    values (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, cast(? as jsonb))""", tenant, month, run, re,
                    e.employmentId(), component, l.getKey(), ++seq, l.getValue(), l.getValue(),
                    "{\"kind\":\"" + k[1] + "\"}");
        }
        return new Emp(no, e, re, costCentre, lines);
    }
}
