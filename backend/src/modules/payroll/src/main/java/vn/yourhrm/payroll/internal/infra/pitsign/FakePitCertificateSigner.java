package vn.yourhrm.payroll.internal.infra.pitsign;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.application.pitsign.PitCertificateSigner;

/**
 * Fake signing adapter (BR-PAY-059 P2) for development and tests, on with {@code yhrm.payroll.pit-sign.adapter=fake}:
 * adds a marker {@code <FakeSignature>} element before the root's closing tag. {@link #nextState} makes the next
 * request PENDING (signed when asked again) or FAILED. Never for production: the signature has no legal value.
 */
@Component
@ConditionalOnProperty(name = "yhrm.payroll.pit-sign.adapter", havingValue = "fake")
public class FakePitCertificateSigner implements PitCertificateSigner {

    /** SIGNED (default), PENDING or FAILED for the next request; reset after use. */
    public static volatile String nextState = SIGNED;

    private static final Map<String, byte[]> PENDING_XML = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "FAKE";
    }

    @Override
    public SignOutcome sign(SignRequest r) {
        String state = nextState;
        nextState = SIGNED;
        String ref = "FAKE-" + UUID.randomUUID();
        if (FAILED.equals(state)) {
            return new SignOutcome(FAILED, ref, null, null, null, "fake: token not available");
        }
        if (PENDING.equals(state)) {
            PENDING_XML.put(ref, r.xml());
            return new SignOutcome(PENDING, ref, null, null, null, "fake: waiting for the token holder");
        }
        return signed(ref, r.xml(), r.leTaxCode());
    }

    @Override
    public SignOutcome status(UUID tenantId, String providerRef) {
        byte[] xml = PENDING_XML.remove(providerRef);
        return xml == null ? new SignOutcome(FAILED, providerRef, null, null, null, "fake: unknown request")
                : signed(providerRef, xml, null);
    }

    private static SignOutcome signed(String ref, byte[] xml, String taxCode) {
        String s = new String(xml, StandardCharsets.UTF_8);
        String subject = "CN=FAKE " + (taxCode == null ? "" : taxCode);
        String mark = "<FakeSignature ref=\"" + ref + "\">" + subject + "</FakeSignature>";
        int end = s.lastIndexOf("</");
        String out = end < 0 ? s + mark : s.substring(0, end) + mark + s.substring(end);
        return new SignOutcome(SIGNED, ref, out.getBytes(StandardCharsets.UTF_8), subject, Instant.now(), null);
    }
}
