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
}
