package vn.yourhrm.payroll.api;

import java.time.Instant;
import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;

/**
 * The payroll golden pack as a gate of the legal-pack publish flow (US-PAY-120, NFR-PAY-008, P17-02). Before the
 * Legal Parameter Service publishes a draft pack, it runs the payroll golden scenarios against the draft values
 * ({@link #verifyDraft}); a payroll consultant then signs the result off for that pack version ({@link #signOff}).
 * The pack is publishable for payroll ({@link #publishable}) only when the latest verification of the version, run
 * with the golden pack and kernel of this release, is not blocking and is signed off APPROVED.
 *
 * <p>Rows belong to the caller's tenant: the platform flow runs under the global tenant (packs for everyone), a
 * tenant may verify its own override draft. No permission check here: the in-process caller is the platform; the
 * REST endpoints check {@link PayrollPermissions#GOLDEN_VERIFY} / {@link PayrollPermissions#GOLDEN_SIGNOFF}.
 */
public interface PayrollGoldenPack {

    /** Values of the draft legal pack: the parameter {@code key} in effect on {@code asOf}, empty when undefined. */
    @FunctionalInterface
    interface DraftValues {
        Optional<Object> value(String key, LocalDate asOf);
    }

    /**
     * One scenario in the verification.
     *
     * @param verdict      FAIL, AFFECTED, DISPUTED_RAN ... (see the golden runner)
     * @param blocking     whether it blocks publication (FAIL, non-deterministic, or a calculation error under the
     *                     draft)
     * @param legalChanged the legal reads ({@code key@date}) whose draft value differs from the value the expected
     *                     amounts assume
     */
    record Finding(String scenarioId, String area, String title, String verdict, boolean blocking, String error,
            List<String> differences, List<String> legalChanged) {
    }

    /** The consultant's decision on a verification. */
    record Signoff(String decision, String consultant, String note, UUID signedBy, Instant signedAt) {
    }

    /**
     * The result of running the golden pack against a draft legal pack version.
     *
     * @param counts   scenarios per verdict
     * @param findings blocking, failed, affected and disputed scenarios (passing and pending ones are only counted)
     * @param current  false once a later verification of the same version superseded it, or when it was run by
     *                 another golden pack / kernel version than this release
     */
    record Verification(UUID id, long legalPackVersion, String goldenPackVersion, String kernelVersion,
            boolean blocking, boolean deterministic, Map<String, Integer> counts, List<Finding> findings,
            String reportSha256, String report, UUID verifiedBy, Instant verifiedAt, Signoff signoff,
            boolean current) {

        /** Not blocking, signed off APPROVED, and run by this release's golden pack and kernel. */
        public boolean publishable() {
            return current && !blocking && signoff != null && "APPROVED".equals(signoff.decision());
        }
    }

    /** Runs the golden pack against the draft values of {@code legalPackVersion} and records the result. */
    Verification verifyDraft(long legalPackVersion, DraftValues draft);

    /**
     * Records the consultant's decision (APPROVED or REJECTED) on the latest verification of the version. APPROVED is
     * refused when the verification is blocking or stale, and needs a note when scenarios are affected by the draft.
     */
    Verification signOff(long legalPackVersion, String decision, String consultant, String note);

    /** The latest verification of the version for the caller's tenant (or, for a tenant, the global one). */
    Optional<Verification> latest(long legalPackVersion);

    /** {@link Verification#publishable()} of the latest verification; false when the version was never verified. */
    boolean publishable(long legalPackVersion);
}
