package vn.yourhrm.people.internal.application.privacy;

import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.PrivacyRequests.AnonymisationConfirmation;

/**
 * Entry of the retention purge (BR-PPL-154, Dev2 ppl-p2) into the privacy stream: runs
 * {@link PrivacyService#anonymise} as an orchestrated step (the retention schedule, not a user, decided it), so the
 * same RESTRICTED / FULL rules, audit steps and crypto-shredding apply as for a data-subject request.
 */
@Component
public class RetentionAnonymiser {

    private final PrivacyService privacy;

    RetentionAnonymiser(PrivacyService privacy) {
        this.privacy = privacy;
    }

    public AnonymisationConfirmation anonymise(UUID personId, String runRef) {
        return ScopedValue.where(PrivacyService.ORCHESTRATED, Boolean.TRUE)
                .call(() -> privacy.anonymise(personId, runRef));
    }
}
