package vn.yourhrm.support;

import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.people.internal.application.documents.DocumentSigning;

/**
 * Fake e-signature provider of People's port (Dev2 ppl-p2, BR-PPL-058/134): envelopes live in memory; tests make the
 * signers sign or decline with {@link #sign} / {@link #decline}. Signed = every signer signed; the "signed" PDF is the
 * sent one.
 */
public class TestDocumentSigning implements DocumentSigning {

    private record Envelope(SendRequest request, Map<String, String> signer, Map<String, Instant> at, String[] state) {
    }

    private final Map<String, Envelope> envelopes = new ConcurrentHashMap<>();

    @Override
    public String code() {
        return "FAKE_ESIGN";
    }

    @Override
    public String send(SendRequest request) {
        String ref = "FAKE-" + request.requestId();
        Map<String, String> s = new ConcurrentHashMap<>();
        request.signers().forEach(x -> s.put(x.email(), "PENDING"));
        envelopes.put(ref, new Envelope(request, s, new ConcurrentHashMap<>(), new String[] {SENT}));
        return ref;
    }

    public SendRequest sent(UUID envelopeId) {
        return envelopes.get("FAKE-" + envelopeId).request();
    }

    /** The signer with this e-mail signs. */
    public void sign(UUID envelopeId, String email) {
        Envelope e = envelopes.get("FAKE-" + envelopeId);
        e.signer().put(email, "SIGNED");
        e.at().put(email, Instant.now());
        if (e.signer().values().stream().allMatch("SIGNED"::equals)) {
            e.state()[0] = SIGNED;
        }
    }

    public void decline(UUID envelopeId, String email) {
        Envelope e = envelopes.get("FAKE-" + envelopeId);
        e.signer().put(email, "DECLINED");
        e.state()[0] = DECLINED;
    }

    @Override
    public Status status(UUID tenantId, String providerRef) {
        Envelope e = envelopes.get(providerRef);
        List<SignerStatus> list = new ArrayList<>();
        e.signer().forEach((m, st) -> list.add(new SignerStatus(m, st, e.at().get(m),
                "DECLINED".equals(st) ? "Không đồng ý điều khoản" : null)));
        return new Status(e.state()[0], list, DECLINED.equals(e.state()[0]) ? "declined-by-signer" : null);
    }

    @Override
    public SignedDocument fetchSigned(UUID tenantId, String providerRef) {
        Envelope e = envelopes.get(providerRef);
        List<Map<String, String>> certs = new ArrayList<>();
        e.request().signers().forEach(s -> certs.add(Map.of("subject", "CN=" + s.name(), "issuer", "CN=FAKE CA",
                "serial", "01", "signedAt", String.valueOf(e.at().get(s.email())))));
        return new SignedDocument("signed.pdf", e.request().pdf(), certs,
                List.of(Map.of("event", "COMPLETED", "at", Instant.now().toString())));
    }

    @Override
    public void cancel(UUID tenantId, String providerRef) {
        Envelope e = envelopes.get(providerRef);
        if (e != null && SENT.equals(e.state()[0])) {
            e.state()[0] = "CANCELLED";
        }
    }
}
