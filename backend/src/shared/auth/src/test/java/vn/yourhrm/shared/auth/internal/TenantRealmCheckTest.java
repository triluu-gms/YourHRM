package vn.yourhrm.shared.auth.internal;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

import java.time.Instant;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Predicate;
import org.junit.jupiter.api.Test;
import org.springframework.security.oauth2.jwt.Jwt;
import vn.yourhrm.shared.common.tenancy.TenantRealms;

/** SP-8 decision c: a token acts only for the tenant whose identity realm issued it. */
class TenantRealmCheckTest {

    private static final UUID SHARED = UUID.fromString("01900000-0000-7000-8000-000000000001");
    private static final UUID ACME = UUID.fromString("01900000-0000-7000-8000-000000000002");
    private static final UUID BETA = UUID.fromString("01900000-0000-7000-8000-000000000003");
    private static final String KC = "https://id.yourhrm.test/realms/";

    private final TenantRealms realms = t -> ACME.equals(t) ? Optional.of("yhrm-t-acme")
            : BETA.equals(t) ? Optional.of("yhrm-t-beta") : Optional.empty();
    private final TenantContextFilter filter = new TenantContextFilter(null, () -> realms);

    private static Jwt token(String issuer) {
        Jwt.Builder b = Jwt.withTokenValue("t").header("alg", "RS256").subject("s")
                .issuedAt(Instant.now()).expiresAt(Instant.now().plusSeconds(60));
        if (issuer != null) {
            b.issuer(issuer);
        }
        return b.build();
    }

    @Test
    void aDedicatedTenantAcceptsOnlyItsOwnRealm() {
        assertThat(filter.issuedByTenantRealm(token(KC + "yhrm-t-acme"), ACME)).isTrue();
        assertThat(filter.issuedByTenantRealm(token(KC + "yhrm-t-beta"), ACME)).isFalse();
        assertThat(filter.issuedByTenantRealm(token(KC + "yourhrm"), ACME)).isFalse();
        assertThat(filter.issuedByTenantRealm(token(null), ACME)).isFalse();
    }

    @Test
    void aSharedTenantNeverAcceptsADedicatedRealm() {
        assertThat(filter.issuedByTenantRealm(token(KC + "yourhrm"), SHARED)).isTrue();
        assertThat(filter.issuedByTenantRealm(token(null), SHARED)).as("tests build tokens without issuer").isTrue();
        assertThat(filter.issuedByTenantRealm(token(KC + "yhrm-t-acme"), SHARED)).isFalse();
    }

    @Test
    void withoutTheSaasModuleNoTenantIsDedicated() {
        TenantContextFilter plain = new TenantContextFilter(null);
        assertThat(plain.issuedByTenantRealm(token(KC + "yourhrm"), ACME)).isTrue();
        assertThat(plain.issuedByTenantRealm(token(KC + "yhrm-t-acme"), ACME)).isFalse();
    }

    @Test
    void realmIsTheLastPathSegmentAfterRealms() {
        assertThat(TenantContextFilter.realmOf(KC + "yhrm-t-acme")).isEqualTo("yhrm-t-acme");
        assertThat(TenantContextFilter.realmOf(KC + "yhrm-t-acme/")).isEqualTo("yhrm-t-acme");
        assertThat(TenantContextFilter.realmOf("https://issuer.example")).isNull();
    }

    @Test
    void trustedIssuersAreTheSharedRealmAndDedicatedRealmsUnderThePrefix() {
        Predicate<String> trusted = SecurityConfiguration.trustedTenantIssuers(KC + "yourhrm", KC + "yhrm-t-");
        assertThat(trusted.test(KC + "yourhrm")).isTrue();
        assertThat(trusted.test(KC + "yhrm-t-acme")).isTrue();
        assertThat(trusted.test(KC + "yourhrm-ops")).as("the operator realm is not a tenant issuer").isFalse();
        assertThat(trusted.test(KC + "master")).isFalse();
        assertThat(trusted.test(KC + "yhrm-t-acme/../master")).isFalse();
        assertThat(trusted.test("https://evil.example/realms/yhrm-t-acme")).isFalse();
        assertThat(trusted.test(null)).isFalse();
        assertThatThrownBy(() -> SecurityConfiguration.trustedTenantIssuers(KC + "yourhrm", KC))
                .isInstanceOf(IllegalStateException.class);
    }
}
