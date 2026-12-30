package vn.yourhrm.saas;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;
import static vn.yourhrm.shared.auth.api.PlatformOperator.PLATFORM_OPS;

import com.jayway.jsonpath.JsonPath;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportCoverage;
import vn.yourhrm.saas.internal.application.lifecycle.TenantExportCoverage.Report;
import vn.yourhrm.shared.common.tenancy.PlatformContext;
import vn.yourhrm.support.IntegrationTest;

/**
 * BR-SAAS-018 / D-dev2-02: every {@code TenantExportContributor} registered in the application applies to the
 * catalogue as declared (no unknown table or column, no table without id, no column supplied twice), and the operator
 * sees which encrypted / pii:P3 columns an export would still omit.
 */
class TenantExportCoverageIT extends IntegrationTest {

    @Autowired
    TenantExportCoverage coverage;

    @Test
    void everyRegisteredContributorMatchesTheCatalogue() throws Exception {
        Report r = PlatformContext.call("test", coverage::report);
        assertThat(r.problems()).as("export contributors that do not match the catalogue").isEmpty();
        assertThat(r.protectedColumns()).isPositive();
        assertThat(r.contributedColumns() + r.omittedColumns()).isEqualTo(r.protectedColumns());
        // hr.person holds ciphertext (national id, tax code...): it is listed, supplied or not
        assertThat(r.coverage()).anySatisfy(t -> {
            assertThat(t.table()).isEqualTo("hr.person");
            assertThat(t.columns()).anySatisfy(c -> assertThat(c.name()).endsWith("_enc"));
        });
        // nothing the platform exports itself is listed
        for (var t : r.coverage()) {
            for (var c : t.columns()) {
                assertThat(c.type().equals("bytea") || "P3".equals(c.piiClass())).as(t.table() + "." + c.name())
                        .isTrue();
            }
        }
    }

    @Test
    void blindIndexesAndDeclaredSecretsAreExcludedByDesign() throws Exception {
        Report r = PlatformContext.call("test", coverage::report);
        Map<String, String> excluded = new java.util.HashMap<>();
        for (var t : r.coverage()) {
            for (var c : t.excluded()) {
                excluded.put(t.table() + "." + c.name(), c.reason() + "/" + c.declaredBy());
            }
            // never both protected and excluded
            List<String> names = t.excluded().stream().map(c -> c.name()).toList();
            assertThat(t.columns()).extracting(c -> c.name()).noneMatch(names::contains);
        }
        // SAAS-P2C-01: every *_bidx, bytea or text, by the platform
        assertThat(excluded).containsEntry("rec.candidate.email_bidx", "BLIND_INDEX/platform")
                .containsEntry("hr.person.national_id_bidx", "BLIND_INDEX/platform")
                .containsEntry("saas.api_client.secret_bidx", "BLIND_INDEX/platform");
        // SAAS-P2C-02: declared by the owning modules
        assertThat(excluded.get("rec.candidate_portal_token.secret_sha256")).startsWith("SECURITY_SECRET/");
        assertThat(excluded.get("rec.portal_signing_key.wrapped_key")).startsWith("SECURITY_SECRET/");
        assertThat(excluded.get("pay.payslip_delivery_preference.pdf_password_enc")).startsWith("SUBJECT_SECRET/");
        assertThat(excluded.get("saas.push_device.token_hash")).startsWith("SECURITY_SECRET/");
        assertThat(r.excludedColumns()).isEqualTo(excluded.size());
        // Core (declared for CORE-P2C-15), audit-chain hashes exported as ordinary columns
        assertThat(excluded.get("core.import_row.payload_enc")).startsWith("TRANSIENT_STAGING/");
        assertThat(excluded.get("core.import_job.wrapped_dek")).startsWith("SECURITY_SECRET/");
        assertThat(excluded.get("core.workflow_action_link.secret_sha256")).startsWith("SECURITY_SECRET/");
        assertThat(ADMIN.queryForList("""
                select column_name from saas.tenant_export_columns('audit.audit_event') where exported""", String.class))
                .contains("prev_hash", "row_hash");
        // what an export would still omit (the modules' remaining contributor work), for the round report
        List<String> omitted = r.coverage().stream().flatMap(t -> t.columns().stream()
                .filter(c -> c.contributor() == null).map(c -> t.table() + "." + c.name())).sorted().toList();
        System.out.println("TENANT-EXPORT-OMITTED " + omitted);
        // P2C2-INTEGRATE: only Core's two encrypted columns remain, supplied by CoreTenantExportContributors
        // (CORE-P2C-15, r2dev1/core): with both branches merged the export is complete
        assertThat(omitted).isSubsetOf("core.legal_entity_bank_account.account_no_enc",
                "core.custom_field_value.value_enc");
        // a text *_bidx never comes out of the row reader
        assertThat(ADMIN.queryForList("""
                select column_name from saas.tenant_export_columns('saas.api_client') where exported""", String.class))
                .doesNotContain("secret_bidx", "previous_secret_bidx").contains("secret_last4");
    }

    @Test
    void theOperatorReadsTheCoverage() throws Exception {
        String body = mvc.perform(get("/api/v1/platform/tenant-exports/coverage")
                        .with(asOperator(UUID.randomUUID(), PLATFORM_OPS)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> tables = JsonPath.read(body, "$.coverage");
        assertThat(tables).isNotEmpty();
        assertThat(JsonPath.<Boolean>read(body, "$.complete")).isEqualTo(
                JsonPath.<Integer>read(body, "$.omittedColumns") == 0);
        assertThat(JsonPath.<Integer>read(body, "$.excludedColumns")).isPositive();
        assertThat(JsonPath.<List<String>>read(body, "$.coverage[*].excluded[*].reason")).contains("BLIND_INDEX");
        mvc.perform(get("/api/v1/platform/tenant-exports/coverage").with(as(FIX.owner(FIX.tenant("cov")))))
                .andExpect(status().is4xxClientError());
    }
}
