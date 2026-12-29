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
    void theOperatorReadsTheCoverage() throws Exception {
        String body = mvc.perform(get("/api/v1/platform/tenant-exports/coverage")
                        .with(asOperator(UUID.randomUUID(), PLATFORM_OPS)))
                .andExpect(status().isOk()).andReturn().getResponse().getContentAsString();
        List<Map<String, Object>> tables = JsonPath.read(body, "$.coverage");
        assertThat(tables).isNotEmpty();
        assertThat(JsonPath.<Boolean>read(body, "$.complete")).isEqualTo(
                JsonPath.<Integer>read(body, "$.omittedColumns") == 0);
        mvc.perform(get("/api/v1/platform/tenant-exports/coverage").with(as(FIX.owner(FIX.tenant("cov")))))
                .andExpect(status().is4xxClientError());
    }
}
