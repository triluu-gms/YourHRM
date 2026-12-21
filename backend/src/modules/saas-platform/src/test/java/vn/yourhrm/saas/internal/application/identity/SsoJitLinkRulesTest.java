package vn.yourhrm.saas.internal.application.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.MatchClaim;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.Preset;
import vn.yourhrm.saas.internal.infra.identity.SsoStore.StoredConnection;
import vn.yourhrm.shared.auth.api.spi.TenantUserDirectory.DirectoryUser;

/** D-dev3-11/16: JIT link rules by employee code (exact after trim, case-insensitive, linked employment, ACTIVE, one). */
class SsoJitLinkRulesTest {

    private static StoredConnection connection(MatchClaim claim) {
        SsoConnection c = new SsoConnection("adfs", Preset.SAML, "ADFS", null, null, null, null, null, null, "urn:x",
                "https://adfs.example.vn/ls", null, claim, "employeeID", List.of(), true, true);
        return new StoredConnection(UUID.randomUUID(), "t0-adfs", c, false, "SYNCED", null, Instant.now(), 1,
                Instant.now(), Instant.now());
    }

    private static DirectoryUser user(String status, boolean employment, String code) {
        return new DirectoryUser(UUID.randomUUID(), "u" + code + "@x.vn", "U", null, status, UUID.randomUUID(), null,
                employment ? UUID.randomUUID() : null, "vi-VN", Set.of(), code);
    }

    private static SsoJitLinkService.Decision decide(List<DirectoryUser> users, String value) {
        return SsoJitLinkService.decide(connection(MatchClaim.EMPLOYEE_CODE),
                new SsoJitLinkService.SignIn("t0-adfs", value, false), users);
    }

    @Test
    void matchesTheLinkedEmploymentsCodeExactlyIgnoringCaseAndSpaces() {
        DirectoryUser lan = user("ACTIVE", true, "NV-001");
        SsoJitLinkService.Decision d = decide(List.of(lan, user("ACTIVE", true, "NV-002")), "  nv-001 ");
        assertThat(d.linked()).isTrue();
        assertThat(d.userAccountId()).isEqualTo(lan.userAccountId());
        assertThat(decide(List.of(lan), "NV-00").reason()).isEqualTo("NO_MATCH");
    }

    @Test
    void anAccountWithoutEmploymentOrAFormerEmployeeIsNeverLinked() {
        // a code on file without an employment link does not count
        assertThat(decide(List.of(user("ACTIVE", false, "NV-009"), user("ACTIVE", true, "NV-001")), "NV-009").reason())
                .isEqualTo("NO_MATCH");
        assertThat(decide(List.of(user("FORMER_EMPLOYEE", true, "NV-010"), user("ACTIVE", true, "NV-001")), "NV-010")
                .reason()).isEqualTo("NO_MATCH");
        assertThat(decide(List.of(user("ACTIVE", true, "NV-011"), user("ACTIVE", true, "nv-011")), "NV-011").reason())
                .isEqualTo("AMBIGUOUS");
    }

    @Test
    void refusedWhileTheDirectoryHasNoEmployeeCodes() {
        // never guessed from the login
        assertThat(decide(List.of(user("ACTIVE", true, null)), "uNV-001@x.vn").reason())
                .isEqualTo("EMPLOYEE_CODE_NOT_SUPPORTED");
    }
}
