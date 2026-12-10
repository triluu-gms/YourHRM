package vn.yourhrm.people.internal.application.privacy;

import java.time.Instant;
import java.util.List;
import java.util.Set;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.PrivacyRequests.AnonymisationConfirmation;
import vn.yourhrm.people.api.PrivacyRequests.ExportPackage;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.privacy.ConsentChecks;
import vn.yourhrm.shared.common.privacy.DataSubjectRequestHandler;

/**
 * People's handler of the SaaS DSR orchestration (CO-07, OUT-33, US-SAAS-043): runs {@link PrivacyService}'s export
 * and anonymisation for an approved request, without a user (the DPO's approval in SaaS authorises it). A live
 * employment refuses erasure (REFUSED with the reason); a RESTRICTED anonymisation is RETAINED_LEGAL with the end of
 * the statutory retention; a FULL one is DONE.
 */
@Component
class PeopleDsrHandler implements DataSubjectRequestHandler {

    private final PrivacyService privacy;

    PeopleDsrHandler(PrivacyService privacy) {
        this.privacy = privacy;
    }

    @Override
    public String module() {
        return "hr";
    }

    @Override
    public Set<String> subjectTypes() {
        return Set.of(ConsentChecks.PERSON);
    }

    @Override
    public ExportPart export(Request request) {
        ExportPackage p = orchestrated(() -> privacy.exportPersonData(request.subjectId(), request.requestRef()));
        return new ExportPart(DONE, p.data(), p.pdfDocumentId(), p.warnings(), p.generatedAt());
    }

    @Override
    public Outcome erase(Request request) {
        try {
            AnonymisationConfirmation c = orchestrated(() -> privacy.anonymise(request.subjectId(),
                    request.requestRef()));
            boolean full = "FULL".equals(c.mode());
            return new Outcome(full ? DONE : RETAINED_LEGAL, c.mode(), c.retainedUntil(), c.cleared(), c.retained(),
                    full ? null : "Labour, social-insurance and tax records kept for the statutory retention period",
                    c.completedAt());
        } catch (ApiException e) {
            if ("employment-live".equals(e.code())) {
                return new Outcome(REFUSED, null, null, List.of(), List.of(), e.getMessage(), Instant.now());
            }
            throw e;
        }
    }

    private static <T> T orchestrated(ScopedValue.CallableOp<T, RuntimeException> op) {
        return ScopedValue.where(PrivacyService.ORCHESTRATED, true).call(op);
    }
}
