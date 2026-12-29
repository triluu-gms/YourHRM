package vn.yourhrm.shared.common.privacy;

import java.time.LocalDate;
import java.util.Objects;
import java.util.Set;
import java.util.UUID;

/**
 * SPI of the single retention scheduler (BR-SAAS-082; R2-02 §5 #27): a module that keeps data of a retention category
 * ({@code saas.retention_policy.data_category}) applies the expiry action to its own records. SaaS owns the policies,
 * the legal floors, the legal holds, the schedule and the run report; the module owns which of its records are past
 * the cut-off and how they are purged / anonymised. Found as Spring beans through this shared interface (SaaS depends
 * on no module).
 *
 * <p>Called in the tenant's {@code TenantContext} (no user); the handler opens its own module transaction. With
 * {@link Request#dryRun()} it only counts. It never touches a record of a held subject or a record a newer law keeps.
 * Results carry counts only, never personal data.
 */
public interface RetentionHandler {

    /** Owner module (schema name), e.g. {@code hr}. */
    String module();

    /** The retention categories this handler applies. */
    Set<String> categories();

    Result apply(Request request);

    /**
     * @param category      the retention category
     * @param action        PURGE | ANONYMISE | CRYPTO_SHRED | ARCHIVE (from the policy)
     * @param anchorEvent   EMPLOYMENT_END | RECORD_DATE | LAST_ACTIVITY (from the policy)
     * @param cutoff        records whose anchor date is before this date are past retention
     * @param heldSubjects  data subjects under a legal hold (PERSON / CANDIDATE ids): never touched
     * @param dryRun        count only, change nothing
     */
    record Request(String category, String action, String anchorEvent, LocalDate cutoff, Set<UUID> heldSubjects,
            boolean dryRun) {

        public Request {
            Objects.requireNonNull(category, "category");
            Objects.requireNonNull(cutoff, "cutoff");
            heldSubjects = heldSubjects == null ? Set.of() : Set.copyOf(heldSubjects);
        }
    }

    /**
     * @param eligible records past the cut-off
     * @param applied  records purged / anonymised (0 in a dry run)
     * @param held     eligible records kept because of a legal hold
     * @param detail   short note, counts only
     */
    record Result(long eligible, long applied, long held, String detail) {
    }
}
