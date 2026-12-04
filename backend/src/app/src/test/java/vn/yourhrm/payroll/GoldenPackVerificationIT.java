package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import java.time.LocalDate;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.http.MediaType;
import vn.yourhrm.payroll.api.PayrollGoldenPack;
import vn.yourhrm.payroll.api.PayrollGoldenPack.Verification;
import vn.yourhrm.payroll.api.PayrollLegalPackJobs;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.application.golden.GoldenPackLoader;
import vn.yourhrm.payroll.internal.domain.golden.GoldenLegalPack;
import vn.yourhrm.shared.common.legal.LegalParameterPackPublished;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * US-PAY-120: the golden pack runs against a draft legal pack before it is published; a blocking result cannot be
 * approved, an approved one makes the version publishable for payroll, and the legal-pack job reports the gate.
 */
class GoldenPackVerificationIT extends IntegrationTest {

    @Autowired
    PayrollGoldenPack golden;

    @Autowired
    PayrollLegalPackJobs jobs;

    @Test
    void aDraftPackIsVerifiedAndSignedOffBeforePublication() throws Exception {
        UUID tenant = FIX.tenant("pay-golden");
        String suffix = tenant.toString().substring(24);
        UUID role = FIX.role(tenant, "PAY_GOLDEN", false, PayrollPermissions.GOLDEN_VERIFY,
                PayrollPermissions.GOLDEN_SIGNOFF);
        UUID viewRole = FIX.role(tenant, "PAY_GOLDEN_RUN", false, PayrollPermissions.GOLDEN_VERIFY);
        TestUser consultant = FIX.user(tenant, "golden-" + suffix + "@test.local");
        TestUser runner = FIX.user(tenant, "golden-run-" + suffix + "@test.local");
        FIX.assign(consultant, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        FIX.assign(runner, viewRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        TenantContext ctx = new TenantContext(tenant, consultant.userId(), null, "golden", null);

        // a draft missing nearly everything: scenarios no longer calculate -> blocking, cannot be approved
        mvc.perform(post("/api/v1/payroll/golden-pack/verifications").with(as(runner))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"legalPackVersion": 7, "values": {"PIT.DEDUCTION.SELF": [{"value": 11000000}]}}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.blocking").value(true))
                .andExpect(jsonPath("$.current").value(true));
        mvc.perform(post("/api/v1/payroll/golden-pack/verifications/7/sign-off").with(as(runner))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"decision": "APPROVED", "consultant": "Nguyễn Văn A"}"""))
                .andExpect(status().isForbidden());
        mvc.perform(post("/api/v1/payroll/golden-pack/verifications/7/sign-off").with(as(consultant))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"decision": "APPROVED", "consultant": "Nguyễn Văn A", "note": "ok"}"""))
                .andExpect(status().isConflict());
        assertThat(TenantContext.callWith(ctx, () -> golden.publishable(7))).isFalse();

        // the draft equal to the BRD 2025 fixture: every scenario still calculates, the 2026 ones are affected
        GoldenLegalPack brd2025 = GoldenPackLoader.load().legalPacks().get("brd-2025");
        Verification v = TenantContext.callWith(ctx, () -> golden.verifyDraft(7, brd2025::value));
        assertThat(v.blocking()).isFalse();
        assertThat(v.deterministic()).isTrue();
        assertThat(v.counts().get("PASS")).isPositive();
        assertThat(v.counts().get("FAIL")).isZero();
        assertThat(v.counts().get("AFFECTED")).isPositive();
        assertThat(v.findings()).anySatisfy(f -> {
            assertThat(f.verdict()).isEqualTo("AFFECTED");
            assertThat(f.legalChanged()).isNotEmpty();
        });
        assertThat(v.reportSha256()).hasSize(64);
        assertThat(v.signoff()).isNull();
        assertThat(v.publishable()).isFalse();
        assertThat(TenantContext.callWith(ctx, () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(7, 6,
                Set.of("PIT.BRACKETS"), List.of(LocalDate.of(2027, 1, 1))))).golden()).isEqualTo("PENDING_SIGNOFF");

        // affected scenarios: approving needs a note
        mvc.perform(post("/api/v1/payroll/golden-pack/verifications/7/sign-off").with(as(consultant))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"decision": "APPROVED", "consultant": "Nguyễn Văn A"}"""))
                .andExpect(status().isUnprocessableEntity());
        mvc.perform(post("/api/v1/payroll/golden-pack/verifications/7/sign-off").with(as(consultant))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"decision": "APPROVED", "consultant": "Nguyễn Văn A",
                                 "note": "2026 scenarios recomputed by hand with the draft values"}"""))
                .andExpect(status().isOk()).andExpect(jsonPath("$.signoff.decision").value("APPROVED"))
                .andExpect(jsonPath("$.signoff.consultant").value("Nguyễn Văn A"));
        assertThat(TenantContext.callWith(ctx, () -> golden.publishable(7))).isTrue();
        mvc.perform(get("/api/v1/payroll/golden-pack/verifications/7").with(as(runner)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.signoff.decision").value("APPROVED"));
        mvc.perform(post("/api/v1/payroll/golden-pack/verifications/7/sign-off").with(as(consultant))
                        .contentType(MediaType.APPLICATION_JSON).content("""
                                {"decision": "REJECTED", "consultant": "Nguyễn Văn A"}"""))
                .andExpect(status().isConflict());
        assertThat(TenantContext.callWith(ctx, () -> jobs.onLegalPackPublished(new LegalParameterPackPublished(7, 6,
                Set.of("PIT.BRACKETS"), List.of(LocalDate.of(2027, 1, 1))))).golden()).isEqualTo("APPROVED");

        // the result and the sign-off are write-once in the database
        assertThatThrownBy(() -> ADMIN.update("update pay.golden_pack_verification set blocking = true"
                + " where tenant_id = ? and id = ?", tenant, v.id())).hasMessageContaining("write-once");

        // a new verification of the version supersedes the signed one: signed off again before publication
        Verification again = TenantContext.callWith(ctx, () -> golden.verifyDraft(7, brd2025::value));
        assertThat(again.id()).isNotEqualTo(v.id());
        assertThat(again.publishable()).isFalse();
        assertThat(ADMIN.queryForObject("select status from pay.golden_pack_verification where tenant_id = ? and"
                + " id = ?", String.class, tenant, v.id())).isEqualTo("SUPERSEDED");
        // a version never verified is not publishable
        assertThat(TenantContext.callWith(ctx, () -> golden.publishable(8))).isFalse();
        mvc.perform(get("/api/v1/payroll/golden-pack/verifications/8").with(as(runner)))
                .andExpect(status().isNotFound());
    }
}
