package vn.yourhrm.saas.internal.application.messaging;

import java.util.Optional;
import java.util.UUID;
import vn.yourhrm.shared.common.delivery.ContactPhones;

/**
 * The stand-in used while no module implements {@link ContactPhones} (D-dev4-11: People implements it, PM assigns
 * the work): it knows no number, so SMS / ZNS notifications are SUPPRESSED with reason {@code no-mobile-number}.
 */
final class UnknownContactPhones implements ContactPhones {

    static final UnknownContactPhones INSTANCE = new UnknownContactPhones();

    private UnknownContactPhones() {
    }

    @Override
    public Optional<String> mobile(UUID tenantId, UUID employmentId) {
        return Optional.empty();
    }
}
