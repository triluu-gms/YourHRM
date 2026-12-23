package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * Dev1 ppl-p2, BR-PPL-039: People's entry for {@code core.ReorgActivated} (Core's {@code OrgRestructured} event). The
 * call is idempotent on {@code eventId} ({@code hr.inbox_message}, consumer {@code people.reorg}) and on the package (one
 * mapping run per package). It reads the package's employee mappings through {@link ReorgPackageSource}, creates an
 * approved REORG batch and starts the asynchronous run (after the caller's commit); at the end People publishes
 * {@code people.ReorgMappingCompleted} and replies to Core.
 *
 * <p>PPL-INTEGRATE: Core's event-bus adapter (or an in-process listener of {@code OrgRestructured}) calls it inside the
 * tenant's {@code TenantContext} once Core P2 is merged.
 */
public interface ReorgActivations {

    IntegrationInbox.Outcome reorgActivated(UUID eventId, UUID packageId, String packageCode, LocalDate effectiveDate);
}
