package vn.yourhrm.recruitment.internal.candidate;

import java.util.List;
import org.springframework.stereotype.Component;

/**
 * Default {@link PersonMatchPort} while People publishes no person-match API (C14): never matches and says so
 * ({@link #available()} false). Replace with a People adapter at integration (REC-INTEGRATE, D-rec-dev2-02).
 */
@Component
class UnavailablePersonMatch implements PersonMatchPort {

    @Override
    public boolean available() {
        return false;
    }

    @Override
    public List<PersonMatch> match(MatchQuery query) {
        return List.of();
    }
}
