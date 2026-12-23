package vn.yourhrm.attendance.internal.application.policy;

import java.time.LocalDate;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import java.util.function.Function;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.OtDetection;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Tolerance;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Toil;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.SetRow;
import vn.yourhrm.attendance.internal.infra.policy.PolicyStore.Subject;

/**
 * The policy set of a kind in force for an employment on a date (BR-ATT-083): the most specific effective-dated
 * assignment (employment, org unit, employee group, legal entity, tenant). Empty = no policy set applies and the
 * phase-1 behaviour stays (shift grace, Core settings per legal entity). No permission check: callers are daily
 * processing and the overtime / TOIL services, which have checked their own. Runs in the caller's transaction.
 */
@Component
public class PolicyResolver {

    /** A resolved policy set: its id and code (stamped on what it produced) and its parsed rules. */
    public record Resolved<T>(UUID setId, String code, T rules) {
    }

    private final PolicyStore store;

    public PolicyResolver(PolicyStore store) {
        this.store = store;
    }

    public Optional<Resolved<Tolerance>> tolerance(UUID employmentId, LocalDate date) {
        return resolve(PolicyRules.TOLERANCE, employmentId, date, PolicyRules::tolerance);
    }

    public Optional<Resolved<OtDetection>> otDetection(UUID employmentId, LocalDate date) {
        return resolve(PolicyRules.OT_DETECTION, employmentId, date, PolicyRules::otDetection);
    }

    public Optional<Resolved<Toil>> toil(UUID employmentId, LocalDate date) {
        return resolve(PolicyRules.TOIL, employmentId, date, PolicyRules::toil);
    }

    private <T> Optional<Resolved<T>> resolve(String kind, UUID employmentId, LocalDate date,
            Function<Map<String, Object>, T> parse) {
        Optional<Subject> s = store.subject(employmentId, date);
        if (s.isEmpty()) {
            return Optional.empty();
        }
        Optional<SetRow> row = store.resolve(kind, s.get(), date);
        return row.map(r -> new Resolved<>(r.id(), r.code(), parse.apply(r.rules())));
    }
}
