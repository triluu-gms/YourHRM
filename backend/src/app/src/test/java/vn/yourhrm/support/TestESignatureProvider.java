package vn.yourhrm.support;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import vn.yourhrm.shared.common.esign.ESignatureProvider;

/**
 * Fake e-signature provider (shared port of BR-CORE-103, used by Core's documents and People's e-contracts): envelopes
 * in memory, signed / declined by the test as a whole ({@link #sign}, {@link #decline}) or signer by signer
 * ({@link #signBy}, {@link #declineBy}; the envelope is SIGNED once every signer signed).
 */
public class TestESignatureProvider implements ESignatureProvider {

    record Envelope(UUID tenantId, SendRequest request, String state, String reason, Map<String, String> signers,
            Map<String, Instant> signedAt) {
    }

    private static final Map<String, Envelope> ENVELOPES = new ConcurrentHashMap<>();
    public static volatile boolean failNextSend;

    public static void sign(String ref) {
        ENVELOPES.computeIfPresent(ref, (k, e) -> new Envelope(e.tenantId(), e.request(), SIGNED, null, e.signers(),
                e.signedAt()));
    }

    public static void decline(String ref, String reason) {
        ENVELOPES.computeIfPresent(ref, (k, e) -> new Envelope(e.tenantId(), e.request(), DECLINED, reason,
                e.signers(), e.signedAt()));
    }

    /** The signer with this e-mail signs; the envelope is SIGNED when all have signed. */
    public static void signBy(String ref, String email) {
        ENVELOPES.computeIfPresent(ref, (k, e) -> {
            e.signers().put(email, SIGNED);
            e.signedAt().put(email, Instant.now());
            boolean all = e.request().signers().stream().allMatch(s -> SIGNED.equals(e.signers().get(s.email())));
            return new Envelope(e.tenantId(), e.request(), all ? SIGNED : SENT, null, e.signers(), e.signedAt());
        });
    }

    public static void declineBy(String ref, String email, String reason) {
        ENVELOPES.computeIfPresent(ref, (k, e) -> {
            e.signers().put(email, DECLINED);
            return new Envelope(e.tenantId(), e.request(), DECLINED, reason, e.signers(), e.signedAt());
        });
    }

    public static boolean cancelled(String ref) {
        return ENVELOPES.containsKey(ref) && "CANCELLED".equals(ENVELOPES.get(ref).state());
    }

    public static byte[] sentContent(String ref) {
        return ENVELOPES.get(ref).request().pdf();
    }

    public static SendRequest sent(String ref) {
        return ENVELOPES.get(ref).request();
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
        ENVELOPES.put(ref, new Envelope(request.tenantId(), request, SENT, null, new ConcurrentHashMap<>(),
                new ConcurrentHashMap<>()));
        return ref;
    }

    @Override
    public Status status(UUID tenantId, String providerRef) {
        Envelope e = envelope(tenantId, providerRef);
        List<SignerStatus> signers = new ArrayList<>();
        for (Signer s : e.request().signers()) {
            String st = e.signers().getOrDefault(s.email(), SENT.equals(e.state()) ? "PENDING" : e.state());
            Instant at = e.signedAt().get(s.email());
            signers.add(new SignerStatus(s.email(), st, at != null ? at : SIGNED.equals(st) ? Instant.now() : null,
                    DECLINED.equals(st) ? e.reason() : null));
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
        List<Map<String, String>> certificates = new ArrayList<>();
        for (Signer s : e.request().signers()) {
            certificates.add(Map.of("subject", "CN=" + s.name(), "issuer", "CN=Test CA", "serial",
                    String.valueOf(s.order()), "signingTime", Instant.now().toString()));
        }
        return new SignedDocument("signed-" + e.request().fileName(), pdf, certificates,
                List.of(Map.of("event", "SIGNED", "at", Instant.now().toString())));
    }

    @Override
    public void cancel(UUID tenantId, String providerRef) {
        Envelope e = envelope(tenantId, providerRef);
        ENVELOPES.put(providerRef, new Envelope(e.tenantId(), e.request(), "CANCELLED", null, e.signers(),
                e.signedAt()));
    }

    private static Envelope envelope(UUID tenantId, String ref) {
        Envelope e = ENVELOPES.get(ref);
        if (e == null || !e.tenantId().equals(tenantId)) {
            throw new IllegalArgumentException("unknown envelope " + ref);
        }
        return e;
    }
}
