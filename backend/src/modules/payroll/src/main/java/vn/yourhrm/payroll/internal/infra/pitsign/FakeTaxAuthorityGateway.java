package vn.yourhrm.payroll.internal.infra.pitsign;

import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.application.pitsign.TaxAuthorityGateway;

/**
 * Fake tax authority connection (BR-PAY-059 P2) for development and tests, on with
 * {@code yhrm.payroll.pit-sign.adapter=fake}: every transmission is SENT and ACCEPTED when asked again; an ISSUE
 * without XML, or {@link #rejectNext}, is REJECTED.
 */
@Component
@ConditionalOnProperty(name = "yhrm.payroll.pit-sign.adapter", havingValue = "fake")
public class FakeTaxAuthorityGateway implements TaxAuthorityGateway {

    public static volatile boolean rejectNext;

    private static final Map<String, String> SENT_REFS = new ConcurrentHashMap<>();

    @Override
    public String name() {
        return "FAKE";
    }

    @Override
    public TransmitOutcome transmit(TransmitRequest r) {
        String ref = "GDT-FAKE-" + UUID.randomUUID();
        if (rejectNext || "ISSUE".equals(r.kind()) && (r.signedXml() == null || r.signedXml().length == 0)) {
            rejectNext = false;
            return new TransmitOutcome(REJECTED, ref, "fake: rejected");
        }
        SENT_REFS.put(ref, r.kind());
        return new TransmitOutcome(SENT, ref, "fake: received");
    }

    @Override
    public TransmitOutcome status(UUID tenantId, String reference) {
        return SENT_REFS.remove(reference) == null ? new TransmitOutcome(REJECTED, reference, "fake: unknown")
                : new TransmitOutcome(ACCEPTED, reference, "fake: accepted");
    }
}
