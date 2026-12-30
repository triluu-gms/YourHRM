package vn.yourhrm.payroll;

import static org.assertj.core.api.Assertions.assertThat;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.post;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

import com.jayway.jsonpath.JsonPath;
import java.nio.charset.StandardCharsets;
import java.util.List;
import java.util.UUID;
import org.junit.jupiter.api.BeforeAll;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.MediaType;
import org.springframework.test.web.servlet.ResultActions;
import vn.yourhrm.core.api.SystemRoles;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.infra.pitsign.FakePitCertificateSigner;
import vn.yourhrm.people.PersonTestData;
import vn.yourhrm.support.IntegrationTest;
import vn.yourhrm.support.TestFixtures;
import vn.yourhrm.support.TestFixtures.TestUser;

/**
 * Digital signature and transmission of PIT withholding certificates (BR-PAY-059 Phase 2, Payroll P2 Dev3) with the
 * fake adapters: an ISSUED certificate is signed once (the certificate becomes SIGNED, the signed XML is kept in Core's
 * document service), sent to the tax authority and accepted; cancelled afterwards it gets a CANCEL notice; an
 * asynchronous signature is refreshed; unsigned certificates cannot be sent; signing needs {@code pay.pit_sign.execute}.
 */
class PitSignIT extends IntegrationTest {

    @Autowired
    SystemRoles systemRoles;

    static final String PIT = "/api/v1/payroll/pit";
    static final String SIGN = PIT + "/sign";

    @Autowired
    ApplicationEventPublisher events;

    @BeforeAll
    static void referenceData() {
        PersonTestData.adminUnits(ADMIN);
    }

    ResultActions postJson(TestUser u, String url, String body) throws Exception {
        return mvc.perform(post(url).with(as(u)).contentType(MediaType.APPLICATION_JSON).content(body));
    }

    static String body(ResultActions r) throws Exception {
        return r.andReturn().getResponse().getContentAsString(StandardCharsets.UTF_8);
    }

    UUID issue(TestUser cb, UUID series, String kind, String who, UUID id) throws Exception {
        String c = body(postJson(cb, PIT + "/certificates", """
                {"seriesId":"%s","recipientKind":"%s","%s":"%s","taxYear":2027,"issueDate":"2028-01-15"}"""
                .formatted(series, kind, who, id)).andExpect(status().isCreated()));
        return UUID.fromString(JsonPath.read(c, "$.id"));
    }

    @Test
    void certificatesAreSignedTransmittedAndCancelled() throws Exception {
        PitCertificateIT.World w = PitCertificateIT.world(mvc, events, "pay-pit-sign");
        TestUser cb = w.cb();
        UUID role = FIX.role(w.tenant(), "PAY_SIGN", false, PayrollPermissions.PIT_SIGN,
                PayrollPermissions.PIT_DECLARATION, PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_UPDATE);
        TestUser signer = FIX.user(w.tenant(), "sign-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(signer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);

        String s = body(postJson(cb, PIT + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"SG/2027/E"}""".formatted(w.le()))
                .andExpect(status().isCreated()));
        UUID series = UUID.fromString(JsonPath.read(s, "$.id"));
        UUID certA = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());

        // nothing signed yet; signing needs pay.pit_sign.execute
        mvc.perform(get(SIGN + "/certificates/" + certA).with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("UNSIGNED"))
                .andExpect(jsonPath("$.signerAvailable").value(true))
                .andExpect(jsonPath("$.signatures.length()").value(0));
        mvc.perform(post(SIGN + "/certificates/" + certA).with(as(cb))).andExpect(status().isForbidden());
        mvc.perform(post(SIGN + "/certificates/" + certA + "/transmit").with(as(signer)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("certificate-not-signed"));

        // signed once
        String signed = body(mvc.perform(post(SIGN + "/certificates/" + certA).with(as(signer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("SIGNED"))
                .andExpect(jsonPath("$.signatures[0].status").value("SIGNED"))
                .andExpect(jsonPath("$.signatures[0].provider").value("FAKE"))
                .andExpect(jsonPath("$.signatures[0].signedSha256").isNotEmpty())
                .andExpect(jsonPath("$.signatures[0].signedDocumentId").isNotEmpty()));
        assertThat((String) JsonPath.read(signed, "$.signatures[0].signerSubject")).startsWith("CN=FAKE");
        mvc.perform(post(SIGN + "/certificates/" + certA).with(as(signer)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("certificate-already-signed"));
        mvc.perform(get(PIT + "/certificates/" + certA).with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("SIGNED"));

        // sent, accepted, not twice
        String sent = body(mvc.perform(post(SIGN + "/certificates/" + certA + "/transmit").with(as(signer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transmissions[0].kind").value("ISSUE"))
                .andExpect(jsonPath("$.transmissions[0].status").value("SENT")));
        String tx = JsonPath.read(sent, "$.transmissions[0].id");
        mvc.perform(post(SIGN + "/transmissions/" + tx + "/refresh").with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.transmissions[0].status").value("ACCEPTED"));
        mvc.perform(post(SIGN + "/certificates/" + certA + "/transmit").with(as(signer)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("certificate-already-transmitted"));

        // cancelled after acceptance: the CANCEL notice
        postJson(cb, PIT + "/certificates/" + certA + "/cancel", "{\"reason\":\"Sai số liệu\"}")
                .andExpect(status().isOk());
        mvc.perform(post(SIGN + "/certificates/" + certA + "/transmit").with(as(signer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.certificateStatus").value("CANCELLED"))
                .andExpect(jsonPath("$.transmissions[0].kind").value("CANCEL"))
                .andExpect(jsonPath("$.transmissions[0].status").value("SENT"));

        // asynchronous signature of another certificate: PENDING, then SIGNED when asked again
        UUID certB = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());
        FakePitCertificateSigner.nextState = "PENDING";
        String pending = body(mvc.perform(post(SIGN + "/certificates/" + certB).with(as(signer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("UNSIGNED"))
                .andExpect(jsonPath("$.signatures[0].status").value("PENDING")));
        String req = JsonPath.read(pending, "$.signatures[0].id");
        mvc.perform(post(SIGN + "/certificates/" + certB).with(as(signer)))
                .andExpect(status().isConflict()).andExpect(jsonPath("$.code").value("certificate-sign-pending"));
        mvc.perform(post(SIGN + "/requests/" + req + "/refresh").with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("SIGNED"));

        // a failed attempt can be retried
        UUID certC = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());
        FakePitCertificateSigner.nextState = "FAILED";
        mvc.perform(post(SIGN + "/certificates/" + certC).with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatures[0].status").value("FAILED"));
        mvc.perform(post(SIGN + "/certificates/" + certC).with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatures[0].status").value("SIGNED"))
                .andExpect(jsonPath("$.signatures.length()").value(2));

        // overview of the legal entity; scoped
        mvc.perform(get(SIGN).param("legalEntityId", w.le().toString()).with(as(cb))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signerAvailable").value(true))
                .andExpect(jsonPath("$.rows.length()").value(3))
                .andExpect(jsonPath("$.rows[?(@.certificateId=='" + certA + "')].transmissionKind").value("CANCEL"));
        mvc.perform(get(SIGN).param("legalEntityId", w.le().toString()).with(as(w.le2Only())))
                .andExpect(status().isNotFound());
        mvc.perform(get(SIGN + "/certificates/" + certA).with(as(w.le2Only()))).andExpect(status().isNotFound());
    }

    /** Signs, sends and accepts a certificate; returns the ISSUE transmission id. */
    void signSendAccept(TestUser signer, UUID cert) throws Exception {
        mvc.perform(post(SIGN + "/certificates/" + cert).with(as(signer))).andExpect(status().isOk());
        String sent = body(mvc.perform(post(SIGN + "/certificates/" + cert + "/transmit").with(as(signer)))
                .andExpect(status().isOk()));
        String tx = JsonPath.read(sent, "$.transmissions[0].id");
        mvc.perform(post(SIGN + "/transmissions/" + tx + "/refresh").with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.transmissions[0].status").value("ACCEPTED"));
    }

    UUID replace(TestUser cb, UUID series, UUID employment, UUID old) throws Exception {
        String rep = body(postJson(cb, PIT + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027,
                 "issueDate":"2028-01-20","replacesId":"%s"}""".formatted(series, employment, old))
                .andExpect(status().isCreated()));
        return UUID.fromString(JsonPath.read(rep, "$.id"));
    }

    /**
     * PAY-P2-22: the replacement of an accepted certificate is preceded by the CANCEL notice of the replaced one (on
     * by default, {@code yhrm.payroll.pit-sign.cancel-replaced}); a rejected notice holds the replacement back.
     */
    @Test
    void aReplacementIsPrecededByTheCancelNoticeOfTheReplacedCertificate() throws Exception {
        PitCertificateIT.World w = PitCertificateIT.world(mvc, events, "pay-pit-sign-repl");
        TestUser cb = w.cb();
        UUID role = FIX.role(w.tenant(), "PAY_SIGN_R", false, PayrollPermissions.PIT_SIGN, PayrollPermissions.PIT_VIEW);
        TestUser signer = FIX.user(w.tenant(), "signr-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(signer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String s = body(postJson(cb, PIT + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"RP/2027/E"}""".formatted(w.le()))
                .andExpect(status().isCreated()));
        UUID series = UUID.fromString(JsonPath.read(s, "$.id"));

        UUID old = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());
        signSendAccept(signer, old);
        UUID repl = replace(cb, series, w.ea(), old);
        mvc.perform(post(SIGN + "/certificates/" + repl).with(as(signer))).andExpect(status().isOk());
        String sent = body(mvc.perform(post(SIGN + "/certificates/" + repl + "/transmit").with(as(signer)))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.transmissions.length()").value(1))
                .andExpect(jsonPath("$.transmissions[0].kind").value("ISSUE")));
        assertThat(JsonPath.<List<String>>read(sent, "$.notes")).anyMatch(n -> n.startsWith("replaced-cancel:")
                && n.endsWith("SENT"));
        mvc.perform(get(SIGN + "/certificates/" + old).with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.certificateStatus").value("REPLACED"))
                .andExpect(jsonPath("$.transmissions[?(@.kind=='CANCEL')].status").value("SENT"));
        assertThat(ADMIN.queryForObject("""
                select count(*) from pay.pit_certificate_sign_transmission
                 where tenant_id = ? and certificate_id = ? and kind = 'CANCEL'""", Integer.class, w.tenant(), old))
                .isOne();

        // a rejected notice holds the replacement back; it can be sent again afterwards
        UUID old2 = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());
        signSendAccept(signer, old2);
        UUID repl2 = replace(cb, series, w.ea(), old2);
        mvc.perform(post(SIGN + "/certificates/" + repl2).with(as(signer))).andExpect(status().isOk());
        vn.yourhrm.payroll.internal.infra.pitsign.FakeTaxAuthorityGateway.rejectNext = true;
        String held = body(mvc.perform(post(SIGN + "/certificates/" + repl2 + "/transmit").with(as(signer)))
                .andExpect(status().isOk()).andExpect(jsonPath("$.transmissions.length()").value(0)));
        assertThat(JsonPath.<List<String>>read(held, "$.notes")).anyMatch(n -> n.startsWith("replacement-not-sent"));
        mvc.perform(post(SIGN + "/certificates/" + repl2 + "/transmit").with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.transmissions[0].kind").value("ISSUE"));
        mvc.perform(post(SIGN + "/certificates/" + old2 + "/transmit").with(as(signer)))
                .andExpect(status().isConflict())
                .andExpect(jsonPath("$.code").value("certificate-already-transmitted"));
    }

    /**
     * PAY-P2-23: signing needs pay.pit_sign.execute with pay.pit.view, not pay.pit.declaration; the issuer signing its
     * own certificate is a SoD WARN (recorded), a Core SAME_ACTOR rule at BLOCK refuses it.
     */
    @Test
    void issuingAndSigningAreSeparateDutiesWarnedThenBlocked() throws Exception {
        PitCertificateIT.World w = PitCertificateIT.world(mvc, events, "pay-pit-sign-sod");
        // PAY-P2C-12: provisioning seeds Core's system SoD rule PAY_PIT_ISSUE_SIGN at WARN
        vn.yourhrm.shared.common.tenancy.TenantContext.callWith(
                new vn.yourhrm.shared.common.tenancy.TenantContext(w.tenant(), null, null, "t", null),
                systemRoles::syncSystemRoles);
        assertThat(ADMIN.queryForMap("""
                select enforcement, is_system, status, permission_code_a, permission_code_b from core.sod_rule
                 where tenant_id = ? and code = 'PAY_PIT_ISSUE_SIGN'""", w.tenant()))
                .containsEntry("enforcement", "WARN").containsEntry("is_system", true)
                .containsEntry("status", "ACTIVE").containsEntry("permission_code_a", PayrollPermissions.PIT_DECLARATION)
                .containsEntry("permission_code_b", PayrollPermissions.PIT_SIGN);
        TestUser cb = w.cb();
        UUID signRole = FIX.role(w.tenant(), "PAY_SIGN_ONLY", false, PayrollPermissions.PIT_SIGN,
                PayrollPermissions.PIT_VIEW);
        TestUser signer = FIX.user(w.tenant(), "signo-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(signer, signRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID bareRole = FIX.role(w.tenant(), "PAY_SIGN_BARE", false, PayrollPermissions.PIT_SIGN);
        TestUser bare = FIX.user(w.tenant(), "signb-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(bare, bareRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String s = body(postJson(cb, PIT + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"SD/2027/E"}""".formatted(w.le()))
                .andExpect(status().isCreated()));
        UUID series = UUID.fromString(JsonPath.read(s, "$.id"));
        UUID cert = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());

        // the signer cannot issue but lists, signs and sends; without pay.pit.view nothing
        postJson(signer, PIT + "/certificates", """
                {"seriesId":"%s","recipientKind":"EMPLOYEE","employmentId":"%s","taxYear":2027}"""
                .formatted(series, w.ea())).andExpect(status().isForbidden());
        mvc.perform(get(SIGN + "/certificates").param("legalEntityId", w.le().toString()).param("taxYear", "2027")
                .with(as(signer))).andExpect(status().isOk()).andExpect(jsonPath("$.length()").value(1))
                .andExpect(jsonPath("$[0].id").value(cert.toString()));
        mvc.perform(post(SIGN + "/certificates/" + cert).with(as(bare))).andExpect(status().isNotFound());
        mvc.perform(post(SIGN + "/certificates/" + cert).with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("SIGNED"))
                .andExpect(jsonPath("$.signatures[0].sodWarning").doesNotExist());
        mvc.perform(post(SIGN + "/certificates/" + cert + "/transmit").with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.transmissions[0].kind").value("ISSUE"));

        // the issuer signing its own certificate: WARN by default, recorded
        UUID bothRole = FIX.role(w.tenant(), "PAY_ISSUE_SIGN", false, PayrollPermissions.PIT_DECLARATION,
                PayrollPermissions.PIT_UPDATE, PayrollPermissions.PIT_VIEW, PayrollPermissions.PIT_SIGN);
        TestUser both = FIX.user(w.tenant(), "signi-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(both, bothRole, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        UUID own = issue(both, series, "EMPLOYEE", "employmentId", w.ea());
        mvc.perform(post(SIGN + "/certificates/" + own).with(as(both))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("SIGNED"))
                .andExpect(jsonPath("$.signatures[0].sodWarning").value("PAY_PIT_ISSUE_SIGN"));
        assertThat(ADMIN.queryForObject("select sod_warning from pay.pit_certificate_sign where certificate_id = ?",
                String.class, own)).isEqualTo("PAY_PIT_ISSUE_SIGN");

        // the tenant raises the seeded system rule to BLOCK on Core's SoD screen (PAY-P2C-12)
        assertThat(ADMIN.update("""
                update core.sod_rule set enforcement = 'BLOCK' where tenant_id = ? and code = 'PAY_PIT_ISSUE_SIGN'""",
                w.tenant())).isEqualTo(1);
        UUID blocked = issue(both, series, "EMPLOYEE", "employmentId", w.ea());
        mvc.perform(post(SIGN + "/certificates/" + blocked).with(as(both)))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("sod-conflict"));
        assertThat(ADMIN.queryForObject("select count(*) from pay.pit_certificate_sign where certificate_id = ?",
                Integer.class, blocked)).isZero();
        mvc.perform(post(SIGN + "/certificates/" + blocked).with(as(signer))).andExpect(status().isOk())
                .andExpect(jsonPath("$.signatureStatus").value("SIGNED"));
    }

    /** P2C (BR-PAY-059): one batch signs, sends, then refreshes the certificates of a legal entity and tax year. */
    @Test
    void aBatchSignsSendsAndRefreshesTheCertificatesOfALegalEntity() throws Exception {
        PitCertificateIT.World w = PitCertificateIT.world(mvc, events, "pay-pit-sign-batch");
        TestUser cb = w.cb();
        UUID role = FIX.role(w.tenant(), "PAY_SIGN", false, PayrollPermissions.PIT_SIGN, PayrollPermissions.PIT_VIEW);
        TestUser signer = FIX.user(w.tenant(), "sign-" + w.tenant().toString().substring(24) + "@test.local");
        FIX.assign(signer, role, "TENANT", List.of(), true, TestFixtures.EPOCH, null);
        String s = body(postJson(cb, PIT + "/certificate-series", """
                {"legalEntityId":"%s","templateCode":"CTT56","symbol":"BT/2027/E"}""".formatted(w.le()))
                .andExpect(status().isCreated()));
        UUID series = UUID.fromString(JsonPath.read(s, "$.id"));
        UUID a = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());
        UUID b = issue(cb, series, "EMPLOYEE", "employmentId", w.ea());
        String batch = """
                {"legalEntityId":"%s","taxYear":2027,"actions":%s}""";

        postJson(cb, SIGN + "/batch", batch.formatted(w.le(), "[\"sign\"]")).andExpect(status().isForbidden());
        postJson(signer, SIGN + "/batch", batch.formatted(w.le(), "[\"delete\"]"))
                .andExpect(status().isUnprocessableContent())
                .andExpect(jsonPath("$.code").value("batch-action-invalid"));

        // sign + send both
        postJson(signer, SIGN + "/batch", batch.formatted(w.le(), "[\"sign\",\"transmit\"]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.certificates").value(2))
                .andExpect(jsonPath("$.counts['sign.done']").value(2))
                .andExpect(jsonPath("$.counts['transmit.done']").value(2))
                .andExpect(jsonPath("$.items.length()").value(4))
                .andExpect(jsonPath("$.items[2].action").value("transmit"))
                .andExpect(jsonPath("$.items[2].outcome").value("SENT"));
        // again: nothing left to sign or send; the refresh step collects the answers
        postJson(signer, SIGN + "/batch", batch.formatted(w.le(), "[]"))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.counts['sign.done']").doesNotExist())
                .andExpect(jsonPath("$.counts['transmit.done']").doesNotExist())
                .andExpect(jsonPath("$.counts['refresh.done']").value(2));
        for (UUID c : List.of(a, b)) {
            mvc.perform(get(SIGN + "/certificates/" + c).with(as(cb))).andExpect(status().isOk())
                    .andExpect(jsonPath("$.signatureStatus").value("SIGNED"))
                    .andExpect(jsonPath("$.transmissions[0].status").value("ACCEPTED"));
        }
        // another legal entity's user does not reach them
        postJson(w.le2Only(), SIGN + "/batch", batch.formatted(w.le(), "[]")).andExpect(status().isForbidden());
    }
}
