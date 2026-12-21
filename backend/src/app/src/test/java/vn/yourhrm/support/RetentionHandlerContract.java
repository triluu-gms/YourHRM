package vn.yourhrm.support;

import static org.assertj.core.api.Assertions.assertThat;

import java.time.LocalDate;
import java.util.Set;
import java.util.UUID;
import org.junit.jupiter.api.Test;
import vn.yourhrm.shared.common.privacy.RetentionHandler;
import vn.yourhrm.shared.common.privacy.RetentionHandler.Request;
import vn.yourhrm.shared.common.privacy.RetentionHandler.Result;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Reusable contract of a {@link RetentionHandler} (BR-SAAS-082, D-dev2-13): every module that implements the SPI for
 * its own data extends this class, seeds three records in each of two tenants and says whether a record is still
 * untouched. The contract checks what the retention scheduler relies on:
 * <ul>
 * <li>the handler names its module and the category under test;</li>
 * <li>a dry run counts (eligible, held) and changes nothing;</li>
 * <li>apply touches only the record past the cut-off of a subject without a legal hold, in the bound tenant only: the
 * held subject's record, the recent record and every record of the other tenant stay.</li>
 * </ul>
 * Guide: {@code docs/02-architecture/retention-handler-spi.md}. Sample: {@code DsrRecordRetentionContractIT}.
 */
public abstract class RetentionHandlerContract extends IntegrationTest {

    /** The three records of one tenant: past the cut-off (free subject), past the cut-off (held subject), recent. */
    public record Seeded(UUID pastFree, UUID pastHeld, UUID heldSubject, UUID recent) {
    }

    /** The cut-off the contract passes; seed "past" records well before it and the "recent" one after it. */
    protected static final LocalDate CUTOFF = LocalDate.now().minusYears(3);

    protected abstract RetentionHandler handler();

    /** The category under test (one of {@code handler().categories()}). */
    protected abstract String category();

    /** The policy action passed to the handler (e.g. ANONYMISE). */
    protected String action() {
        return "ANONYMISE";
    }

    /** The policy anchor passed to the handler (e.g. RECORD_DATE). */
    protected String anchorEvent() {
        return "RECORD_DATE";
    }

    /** A new tenant with whatever the module needs (legal entity, people...). */
    protected UUID tenant(String slug) {
        return FIX.tenant(slug);
    }

    /** Seeds the three records of {@code tenant} (as the admin connection, RLS off). */
    protected abstract Seeded seed(UUID tenant);

    /** Whether the record still holds its personal data (not yet purged / anonymised). */
    protected abstract boolean untouched(UUID tenant, UUID record);

    protected Result apply(UUID tenant, Set<UUID> held, boolean dryRun) throws Exception {
        return TenantContext.callWith(new TenantContext(tenant, null, "retention", "contract-test", null),
                () -> handler().apply(new Request(category(), action(), anchorEvent(), CUTOFF, held, dryRun)));
    }

    @Test
    void namesItsModuleAndCategory() {
        assertThat(handler().module()).isNotBlank().matches("[a-z_]+");
        assertThat(handler().categories()).contains(category());
    }

    @Test
    void aDryRunCountsAndChangesNothing() throws Exception {
        UUID t = tenant("rc-dry");
        Seeded s = seed(t);
        Result r = apply(t, Set.of(s.heldSubject()), true);
        assertThat(r.eligible()).isEqualTo(2);
        assertThat(r.held()).isEqualTo(1);
        assertThat(r.applied()).isZero();
        assertThat(untouched(t, s.pastFree())).isTrue();
        assertThat(untouched(t, s.pastHeld())).isTrue();
        assertThat(untouched(t, s.recent())).isTrue();
    }

    @Test
    void applyTouchesOnlyThePastRecordOfAFreeSubjectInTheBoundTenant() throws Exception {
        UUID t = tenant("rc-app");
        UUID other = tenant("rc-oth");
        Seeded s = seed(t);
        Seeded o = seed(other);
        Result r = apply(t, Set.of(s.heldSubject()), false);
        assertThat(r.applied()).isEqualTo(1);
        assertThat(r.held()).isEqualTo(1);
        assertThat(untouched(t, s.pastFree())).isFalse();
        assertThat(untouched(t, s.pastHeld())).as("held subject").isTrue();
        assertThat(untouched(t, s.recent())).as("recent").isTrue();
        assertThat(untouched(other, o.pastFree())).as("another tenant").isTrue();
        assertThat(untouched(other, o.pastHeld())).as("another tenant").isTrue();
        assertThat(untouched(other, o.recent())).as("another tenant").isTrue();
        // idempotent: a second run finds nothing more to do
        assertThat(apply(t, Set.of(s.heldSubject()), false).applied()).isZero();
    }
}
