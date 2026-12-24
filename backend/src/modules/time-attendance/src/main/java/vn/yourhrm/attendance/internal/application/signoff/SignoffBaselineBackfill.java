package vn.yourhrm.attendance.internal.application.signoff;

import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.MissingBaseline;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Dev4 ta-p2-r3 (D-ta-r2-dev4-05): confirmations (BR-ATT-077) and sign-offs (BR-ATT-078) given before round 2 have no
 * stored figures, so a recalculation never asks for a new confirmation or revokes them. This one-time backfill stores
 * the current figures as their baseline, exactly as an answer / a signature does now
 * ({@link SignoffStore#summaries}, {@link TimesheetFigureWatcher#unitHash}), for the answers (any status) and SIGNED
 * sign-offs of OPEN / IN_REVIEW periods of the current tenant that have none. Safe to run again: only rows still
 * without a baseline are written (never an existing one), so a second run writes nothing. Closed / locked periods
 * are frozen and left alone. Runs in the nightly job (step {@code SIGNOFF_BASELINE}, a no-op once done) and by hand
 * at deploy ({@code POST /timesheet-signoffs/baseline-backfill}, {@code att.job.run}).
 */
@Service
public class SignoffBaselineBackfill {

    public record Result(int confirmations, int signoffs) {
    }

    private static final Logger log = LoggerFactory.getLogger(SignoffBaselineBackfill.class);

    private final SignoffStore store;
    private final AuthorizationService authz;

    SignoffBaselineBackfill(SignoffStore store, AuthorizationService authz) {
        this.store = store;
        this.authz = authz;
    }

    /** By hand (at deploy): needs {@code att.job.run} for the whole tenant. */
    @AttTransactional
    public Result runByHand() {
        if (!authz.hasTenantWidePermission(AttendancePermissions.JOB_RUN)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "tenant-scope-required",
                    "The baseline backfill needs att.job.run for the whole tenant");
        }
        return run();
    }

    @AttTransactional
    public Result run() {
        int confirmations = 0;
        for (MissingBaseline m : store.confirmationsWithoutSummary()) {
            Map<UUID, String> s = store.summaries(m.periodId(), m.legalEntityId(), m.periodStart(), m.periodEnd(),
                    m.subjectId(), null);
            if (store.backfillConfirmationSummary(m.id(), s.getOrDefault(m.subjectId(), "{}"))) {
                confirmations++;
            }
        }
        int signoffs = 0;
        for (MissingBaseline m : store.signoffsWithoutHash()) {
            String hash = TimesheetFigureWatcher.unitHash(store, m.periodId(), m.legalEntityId(), m.subjectId(),
                    m.periodStart(), m.periodEnd());
            if (store.backfillSignoffHash(m.id(), hash)) {
                signoffs++;
            }
        }
        if (confirmations + signoffs > 0) {
            log.info("Timesheet confirmation / sign-off baseline backfilled: {} answers, {} sign-offs", confirmations,
                    signoffs);
        }
        return new Result(confirmations, signoffs);
    }
}
