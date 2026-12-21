package vn.yourhrm.saas.internal.domain.identity;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.BrokerDefinition;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.MatchClaim;
import vn.yourhrm.saas.internal.domain.identity.SsoConnection.Preset;

class SsoConnectionTest {

    /** Self-signed test certificate (CN=idp.test.invalid), public only. */
    public static final String CERT = "MIIDFzCCAf+gAwIBAgIURgIBqAAxTmi0XFNJAQkVZ/0zRBcwDQYJKoZIhvcNAQELBQAwGzEZMBcGA1UEAwwQaWRwLnRlc3QuaW52YWxpZDAeFw0yNjEyMTUxMjQ5NTdaFw0zNjEyMTIxMjQ5NTdaMBsxGTAXBgNVBAMMEGlkcC50ZXN0LmludmFsaWQwggEiMA0GCSqGSIb3DQEBAQUAA4IBDwAwggEKAoIBAQCr4VytK/VF3RF4SNiy1sf14cOfScm8LkwBH1vjVYgGaBcV9Yg87ThCOtk6POx4FDx1H8jyOhVgQuV54GuyKoFNE9v65kYAkdWxEwmehqa+rMxDWd2xl0YkWDFm0sPUOAabQGC8y8xcA5uaxZhL/qwaABbsAjSah5eXZ+L2sxTh7+s67J0fPEEr9toLxq3Qcyv5LN8itdcV2FQ5kpiB9xEtpCCZtNPEkoBZkhjCAD+lxIIHHNP0SGG+1VGuh02Qp96Kg0NdLGkOlB6G38nnbH7LlX04SbkNI2k4kCPOEh5gRAE88KBBht0cKbMX9qhcmXdt62S37hNf9vIvOfT6767pAgMBAAGjUzBRMB0GA1UdDgQWBBQeU0uI+6oedUAxNUP7C4vc/RyrMzAfBgNVHSMEGDAWgBQeU0uI+6oedUAxNUP7C4vc/RyrMzAPBgNVHRMBAf8EBTADAQH/MA0GCSqGSIb3DQEBCwUAA4IBAQAKfRjW6J9yJx++Wg9B4n/q09iu0+okKppo7MAJB4nRKoerzkwadUO6LjX2bNekSOhzSkMqRnON96voFkBXiKHFeUYSYIiCez7OlslaUHRs3W86PIuvFo6/O6zoj9y8Eb5yFf5DRo+rg0b1FKQZgq7gmM1d1UmZXA1JXzpZnbjszCkTPLyZeyySH2THeAwW6KpSf6O3bPNQw+eLe6gHVjfB8W8uNPAWSQ1E55krr67FgMvqslyyTiHhX4OsShX8c3kGCHBamw3L2GMAumO3Hl5S8JazLUF3JRgSZ7VqQAh/Ouoh5dX2YARE5AApN2KFEFRhiAu3N/eYvLv+LTs79Wzq";

    static SsoConnection entra(MatchClaim match, String claim) {
        return new SsoConnection("entra", Preset.ENTRA, "Microsoft 365", null, "client-1",
                "11111111-2222-3333-4444-555555555555", null, null, null, null, null, null, match, claim,
                List.of("Acme.vn"), true, true);
    }

    @Test
    void validatesEachPreset() {
        assertThat(entra(MatchClaim.EMAIL, null).violations()).isEmpty();
        assertThat(entra(MatchClaim.UPN, null).violations()).containsKey("claimName");
        SsoConnection oidc = new SsoConnection("Bad Alias", Preset.OIDC, "x", "http://idp", "c", null, null, null,
                null, null, null, null, null, null, List.of("not a domain"), true, false);
        assertThat(oidc.violations()).containsKeys("alias", "issuer", "authorizationUrl", "tokenUrl", "jwksUrl",
                "emailDomains");
        SsoConnection saml = new SsoConnection("adfs", Preset.SAML, "ADFS", null, null, null, null, null, null,
                "urn:adfs", "https://adfs.acme.vn/adfs/ls", "-----BEGIN CERTIFICATE-----\n" + CERT
                        + "\n-----END CERTIFICATE-----", MatchClaim.EMPLOYEE_CODE, "employeeID", List.of(), true, true);
        assertThat(saml.violations()).isEmpty();
        assertThat(new SsoConnection("adfs", Preset.SAML, "ADFS", null, null, null, null, null, null, "urn:adfs",
                "https://adfs.acme.vn/adfs/ls", "not-a-cert", null, null, List.of(), true, true).violations())
                .containsKey("samlSigningCert");
    }

    @Test
    void entraBecomesAnOidcBrokerOfOneDirectoryWithClaimMappers() {
        BrokerDefinition b = entra(MatchClaim.UPN, "upn").toBroker("t123-entra", "yhrm sso link existing");
        assertThat(b.providerId()).isEqualTo("oidc");
        assertThat(b.config()).containsEntry("issuer",
                        "https://login.microsoftonline.com/11111111-2222-3333-4444-555555555555/v2.0")
                .containsEntry("kc.org.domain", "acme.vn").containsEntry("validateSignature", "true")
                .doesNotContainKey("clientSecret");
        assertThat(b.firstBrokerLoginFlowAlias()).isEqualTo("yhrm sso link existing");
        assertThat(b.mappers()).extracting(SsoConnection.BrokerMapper::name).containsExactly("yhrm-email", "yhrm-upn");
        assertThat(b.mappers().get(1).config()).containsEntry("claim", "upn")
                .containsEntry("user.attribute", SsoConnection.ATTR_UPN);
    }

    @Test
    void samlMatchesByAttributeAndJitOffStillUsesTheLinkFlow() {
        SsoConnection saml = new SsoConnection("adfs", Preset.SAML, "ADFS", null, null, null, null, null, null,
                "urn:adfs", "https://adfs.acme.vn/adfs/ls", CERT, MatchClaim.EMPLOYEE_CODE, "employeeID", List.of(),
                false, true);
        BrokerDefinition b = saml.toBroker("t1-adfs", "flow");
        assertThat(b.providerId()).isEqualTo("saml");
        assertThat(b.config()).containsEntry("principalType", "ATTRIBUTE").containsEntry("principalAttribute",
                "employeeID").containsEntry("signingCertificate", CERT);
        // D-dev3-15: JIT off still goes through the yhrm link flow (the backend refuses), never Keycloak's default
        assertThat(b.firstBrokerLoginFlowAlias()).isEqualTo("flow");
        assertThat(b.mappers().get(1).type()).isEqualTo("saml-user-attribute-idp-mapper");
        assertThat(b.mappers().get(1).config()).containsEntry("user.attribute", SsoConnection.ATTR_EMPLOYEE_CODE);
    }

    @Test
    void googleRestrictsToTheWorkspaceDomain() {
        BrokerDefinition b = new SsoConnection("google", Preset.GOOGLE, "Google", null, "gid", null, null, null, null,
                null, null, null, null, null, List.of("acme.vn"), true, true).toBroker("t1-google", "f");
        assertThat(b.providerId()).isEqualTo("google");
        assertThat(b.config()).containsEntry("hostedDomain", "acme.vn");
    }
}
