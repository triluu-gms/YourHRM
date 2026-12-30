package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.Callable;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher;
import vn.yourhrm.payroll.internal.infra.PayPiiCipher.Subject;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.saas.api.TenantExportContributor;
import vn.yourhrm.saas.api.TenantExportExclusion;
import vn.yourhrm.saas.api.TenantExportExclusions;
import vn.yourhrm.shared.common.id.Ids;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler.Request;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;
import vn.yourhrm.support.TestLegalParameters;

/**
 * P2C Dev4: the Payroll part of the privacy runtime. The tenant export (BR-SAAS-018) gets the clear values of the
 * sealed P3 columns of {@code pay} from Payroll's contributors, never the payslip password; the data-subject-request
 * handler (BR-SAAS-081, module {@code pay}) exports the person's payroll records with their own P3 values decrypted
 * and, on erasure, clears the payslip password and keeps the payroll records RETAINED_LEGAL until the end of the
 * retention classes (unknown while the employment is live).
 */
class PayrollPrivacyIT extends IntegrationTest {

    static final LocalDate HIRE = LocalDate.of(2026, 1, 1);

    @Autowired
    ApplicationEventPublisher events;

    @Autowired
    List<TenantExportContributor> contributors;

    @Autowired
    List<DataSubjectRequestHandler> handlers;

    @Autowired
    List<TenantExportExclusions> exclusions;

    @Autowired
    PayPiiCipher cipher;

    record World(UUID tenant, UUID le, UUID person, UUID employment, UUID payee, TestUser admin) {
    }

    World world(String slug) throws Exception {
        UUID tenant = FIX.tenant(slug);
        String suffix = tenant.toString().substring(24);
        UUID le = FIX.legalEntity(tenant, "LE1");
        UUID role = FIX.role(tenant, "PAY_PRIV", false, PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_UPDATE);
        TestUser admin = FIX.user(tenant, "priv-" + suffix + "@test.local");
        FIX.assign(admin, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID person = Ids.newId();
        UUID employment = Ids.newId();
        SimulationIT.in(admin, () -> {
            events.publishEvent(new EmployeeHired(tenant, le, person, employment, HIRE, false, "NEW", "E-" + suffix,
                    "Trần Thị Riêng", HIRE, null, null, "EMPLOYEE", null, null, null, null, null, null, null, null,
                    null, null, List.of()));
            return null;
        });
        String body = mvc.perform(post("/api/v1/payroll/casual/payees").with(as(admin))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"fullName":"Trần Thị Riêng","idDocType":"CCCD","nationalId":"001190054321",
                                 "bankCode":"VCB","accountNo":"0071000999888"}"""))
                .andExpect(status().isCreated()).andReturn().getResponse().getContentAsString();
        UUID payee = UUID.fromString(JsonPath.read(body, "$.id"));
        ADMIN.update("update pay.casual_payee set hr_person_id = ? where tenant_id = ? and id = ?", person, tenant,
                payee);
        // the cached personal tax code (a copy of People's) and a payslip password, sealed with the person's key
        PayPiiCipher.Sealed tax = in(tenant, () -> cipher.encrypt(Subject.person(tenant, person), "tax_code",
                "0109876543"));
        ADMIN.update("""
                update pay.employee_pay_profile set tax_code_enc = ?, tax_code_last4 = '6543', subject_key_version = ?
                 where tenant_id = ? and employment_id = ?""", tax.ciphertext(), tax.keyVersion(), tenant, employment);
        PayPiiCipher.Sealed pwd = in(tenant, () -> cipher.encrypt(Subject.person(tenant, person),
                "payslip_delivery_preference.pdf_password", "Mat-khau-9x"));
        ADMIN.update("""
                insert into pay.payslip_delivery_preference (tenant_id, person_id, pdf_password_enc, password_set_at,
                       subject_key_version)
                values (?, ?, ?, now(), ?)""", tenant, person, pwd.ciphertext(), pwd.keyVersion());
        return new World(tenant, le, person, employment, payee, admin);
    }

    static <T> T in(UUID tenant, Callable<T> op) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "dsr", null, null), op);
    }

    TenantExportContributor contributor(String table) {
        List<TenantExportContributor> mine = contributors.stream().filter(c -> table.equals(c.table())).toList();
        assertThat(mine).as(table).hasSize(1);
        return mine.getFirst();
    }

    DataSubjectRequestHandler pay() {
        List<DataSubjectRequestHandler> pay = handlers.stream().filter(h -> "pay".equals(h.module())).toList();
        assertThat(pay).as("one pay handler (fanout_status key)").hasSize(1);
        return pay.getFirst();
    }

    @Test
    void tenantExportGetsTheClearP3ValuesButNeverThePayslipPassword() throws Exception {
        World w = world("pay-priv-export");
        assertThat(contributors.stream().filter(c -> c.table().startsWith("pay.")).map(TenantExportContributor::table))
                .containsExactlyInAnyOrder("pay.employee_pay_profile", "pay.casual_payee", "pay.bank_payment_line");
        assertThat(contributors.stream().filter(c -> c.table().startsWith("pay."))
                .flatMap(c -> c.columns().stream())).doesNotContain("pdf_password_enc");
        // SAAS-P2C-02: declared excluded by design (SUBJECT_SECRET), so it does not make the export incomplete, and
        // the platform's row reader never carries it; whether and when it was set is exported
        Map<String, TenantExportExclusion> declared = new java.util.HashMap<>();
        exclusions.forEach(e -> declared.putAll(e.excludedColumns()));
        assertThat(declared).containsEntry("pay.payslip_delivery_preference.pdf_password_enc",
                TenantExportExclusion.SUBJECT_SECRET);
        List<String> rows = ADMIN.queryForList("""
                select r::text from saas.export_tenant_rows(?, 'pay.payslip_delivery_preference', null, 10,
                       array['pdf_password_enc']) r""", String.class, w.tenant());
        assertThat(rows).hasSize(1);
        assertThat(rows.getFirst()).contains("\"password_set_at\"").doesNotContain("pdf_password");

        UUID profile = ADMIN.queryForObject("select id from pay.employee_pay_profile where tenant_id = ? and "
                + "employment_id = ?", UUID.class, w.tenant(), w.employment());
        Map<UUID, Map<String, Object>> p = in(w.tenant(), () -> contributor("pay.employee_pay_profile")
                .values(w.tenant(), List.of(profile)));
        assertThat(p.get(profile)).containsEntry("tax_code_enc", "0109876543").containsEntry("si_number_enc", null);

        Map<UUID, Map<String, Object>> c = in(w.tenant(), () -> contributor("pay.casual_payee")
                .values(w.tenant(), List.of(w.payee(), Ids.newId())));
        assertThat(c).containsOnlyKeys(w.payee());
        assertThat(c.get(w.payee())).containsEntry("national_id_enc", "001190054321")
                .containsEntry("account_no_enc", "0071000999888").containsEntry("tax_code_enc", null);

        // another tenant's rows are never returned
        UUID other = FIX.tenant("pay-priv-export-other");
        assertThat(in(other, () -> contributor("pay.casual_payee").values(other, List.of(w.payee())))).isEmpty();
    }

    @Test
    void dsrExportsThePayrollRecordsAndErasureKeepsThemRetainedLegal() throws Exception {
        World w = world("pay-priv-dsr");
        DataSubjectRequestHandler pay = pay();
        var export = in(w.tenant(), () -> pay.export(new Request(Ids.newId(), "DSR-P1", "PERSON", w.person())));
        assertThat(export.status()).isEqualTo(DataSubjectRequestHandler.DONE);
        Map<String, List<Map<String, Object>>> data = export.data();
        assertThat(data).containsKeys("pay.employee_pay_profile", "pay.casual_payee",
                "pay.payslip_delivery_preference");
        assertThat(data.get("pay.employee_pay_profile")).hasSize(1).first().satisfies(r -> assertThat(r)
                .containsEntry("tax_code", "0109876543").containsEntry("tax_code_last4", "6543")
                .doesNotContainKeys("tax_code_enc", "tax_code_bidx", "tenant_id"));
        assertThat(data.get("pay.casual_payee")).first().satisfies(r -> assertThat(r)
                .containsEntry("national_id", "001190054321").containsEntry("account_no", "0071000999888")
                .doesNotContainKeys("national_id_enc", "national_id_bidx"));
        assertThat(data.get("pay.payslip_delivery_preference")).first().satisfies(r -> assertThat(r)
                .containsEntry("passwordSet", true).doesNotContainKey("pdf_password_enc")
                .doesNotContainValue("Mat-khau-9x"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from audit.audit_event where tenant_id = ? and action = 'DSR_EXPORT'
                   and object_type = 'person'""", Integer.class, w.tenant())).isEqualTo(1);
        // a person Payroll does not know
        assertThat(in(w.tenant(), () -> pay.export(new Request(Ids.newId(), "DSR-P0", "PERSON", Ids.newId())))
                .status()).isEqualTo(DataSubjectRequestHandler.NOT_APPLICABLE);

        // erasure while the employment is live: password cleared, records retained, end unknown
        var live = in(w.tenant(), () -> pay.erase(new Request(Ids.newId(), "DSR-E1", "PERSON", w.person())));
        assertThat(live.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(live.retainedUntil()).isNull();
        assertThat(live.cleared()).containsExactly("pay.payslip_delivery_preference.pdf_password_enc");
        assertThat(ADMIN.queryForObject("""
                select status || ':' || (pdf_password_enc is null) from pay.payslip_delivery_preference
                 where tenant_id = ? and person_id = ?""", String.class, w.tenant(), w.person()))
                .isEqualTo("PASSWORD_CLEARED:true");
        assertThat(ADMIN.queryForObject("select count(*) from pay.employee_pay_profile where tenant_id = ?",
                Integer.class, w.tenant())).isEqualTo(1);

        // the employment ended: the retention end is the latest of the classes (10 years from the end here)
        ADMIN.update("""
                update pay.employee_pay_profile set employment_status = 'TERMINATED', end_date = '2027-03-31'
                 where tenant_id = ? and employment_id = ?""", w.tenant(), w.employment());
        var ended = in(w.tenant(), () -> pay.erase(new Request(Ids.newId(), "DSR-E2", "PERSON", w.person())));
        assertThat(ended.retainedUntil()).as("a retention parameter is missing").isNull();
        for (String key : List.of("RETENTION.PAYROLL_RECORD_YEARS", "RETENTION.TAX_RETURN_YEARS",
                "RETENTION.SI_RECORD_YEARS", "RETENTION.ACCOUNTING_DOCUMENT_YEARS")) {
            TestLegalParameters.define(w.tenant(), key, key.contains("SI") ? 20 : 10);
        }
        var known = in(w.tenant(), () -> pay.erase(new Request(Ids.newId(), "DSR-E3", "PERSON", w.person())));
        assertThat(known.status()).isEqualTo(DataSubjectRequestHandler.RETAINED_LEGAL);
        assertThat(known.cleared()).isEmpty();
        assertThat(known.retainedUntil()).isAfterOrEqualTo(LocalDate.of(2047, 3, 31));
    }
}
