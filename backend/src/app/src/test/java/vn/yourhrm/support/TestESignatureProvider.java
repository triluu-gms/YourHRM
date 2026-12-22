package vn.yourhrm.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.shared.common.esign.ESignatureProvider;

/** Fake e-signature provider: envelopes in memory, signed / declined by the test. */
public class TestESignatureProvider implements ESignatureProvider {

    record Envelope(UUID tenantId, SendRequest request, String state, String reason) {
    }

    private static final Map<String, Envelope> ENVELOPES = new ConcurrentHashMap<>();
    public static volatile boolean failNextSend;

    public static void sign(String ref) {
        ENVELOPES.computeIfPresent(ref, (k, e) -> new Envelope(e.tenantId(), e.request(), SIGNED, null));
    }

    public static void decline(String ref, String reason) {
        ENVELOPES.computeIfPresent(ref, (k, e) -> new Envelope(e.tenantId(), e.request(), DECLINED, reason));
    }

    public static boolean cancelled(String ref) {
        return ENVELOPES.containsKey(ref) && "CANCELLED".equals(ENVELOPES.get(ref).state());
    }

    public static byte[] sentContent(String ref) {
        return ENVELOPES.get(ref).request().pdf();
    }

    @Override
    public String code() {
        return "TEST_CA";
    }

    @Override
    public String send(SendRequest request) {
        if (failNextSend) {
            failNextSend = false;
            throw new IllegalStateException("provider down");
        }
        String ref = "env-" + request.requestId();
        ENVELOPES.put(ref, new Envelope(request.tenantId(), request, SENT, null));
        return ref;
    }

    @Override
    public Status status(UUID tenantId, String providerRef) {
        Envelope e = envelope(tenantId, providerRef);
        List<SignerStatus> signers = new ArrayList<>();
        for (Signer s : e.request().signers()) {
            signers.add(new SignerStatus(s.email(), e.state(), SIGNED.equals(e.state()) ? Instant.now() : null,
                    DECLINED.equals(e.state()) ? e.reason() : null));
        }
        return new Status(e.state(), signers, e.reason());
    }

    @Override
    public SignedDocument fetchSigned(UUID tenantId, String providerRef) {
        Envelope e = envelope(tenantId, providerRef);
        if (!SIGNED.equals(e.state())) {
            throw new IllegalStateException("not signed");
        }
        byte[] pdf = ("%PDF-1.7\n% signed " + providerRef + "\n%%EOF").getBytes(StandardCharsets.US_ASCII);
        return new SignedDocument("signed-" + e.request().fileName(), pdf,
                List.of(Map.of("subject", "CN=" + e.request().signers().getFirst().name(), "issuer", "CN=Test CA",
                        "serial", "01", "signingTime", Instant.now().toString())),
                List.of(Map.of("event", "SIGNED", "at", Instant.now().toString())));
    }

    @Override
    public void cancel(UUID tenantId, String providerRef) {
        Envelope e = envelope(tenantId, providerRef);
        ENVELOPES.put(providerRef, new Envelope(e.tenantId(), e.request(), "CANCELLED", null));
    }

    private static Envelope envelope(UUID tenantId, String ref) {
        Envelope e = ENVELOPES.get(ref);
        if (e == null || !e.tenantId().equals(tenantId)) {
            throw new IllegalArgumentException("unknown envelope " + ref);
        }
        return e;
    }
}
