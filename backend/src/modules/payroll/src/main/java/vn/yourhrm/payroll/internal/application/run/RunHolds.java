package vn.yourhrm.payroll.internal.application.run;

import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.stereotype.Component;
import org.springframework.transaction.PlatformTransactionManager;
import org.springframework.transaction.support.TransactionTemplate;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.attendance.api.AttendanceResults.HoldOutcome;
import vn.yourhrm.attendance.api.PayrollInbound;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.run.RunStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.AttVersion;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * The close-hold protocol with T&amp;A (BR-PAY-082..084, ADR-0019, D1): holds are acquired and released synchronously
 * through T&amp;A's API ({@code att.attendance_result_hold} is the authority, in T&amp;A's own transaction) and then
 * mirrored in {@code pay.run_attendance_version} in a Payroll transaction. Approval and unlock are delivered to T&amp;A
 * after Payroll committed (it locks / reopens the periods; locking cannot fail, so approval never rolls back).
 */
@Component
class RunHolds {

    private static final Logger log = LoggerFactory.getLogger(RunHolds.class);

    /** A hold granted by T&amp;A for one mirror row. */
    record Granted(AttVersion version, UUID holdId) {
    }

    private final RunStore store;
    private final ObjectProvider<AttendanceResults> attendance;
    private final ObjectProvider<PayrollInbound> inbound;
    private final TransactionTemplate tx;

    RunHolds(RunStore store, ObjectProvider<AttendanceResults> attendance, ObjectProvider<PayrollInbound> inbound,
            @Qualifier(PayDb.TX) PlatformTransactionManager payTransactionManager) {
        this.store = store;
        this.attendance = attendance;
        this.inbound = inbound;
        this.tx = new TransactionTemplate(payTransactionManager);
    }

    /**
     * Acquires a hold for every current attendance version of the run. On a refusal the holds granted so far are
     * released (WITHDRAWN) and the submit fails with 409 {@code hold-refused}.
     */
    List<Granted> acquire(UUID runId, List<AttVersion> versions) {
        List<Granted> granted = new ArrayList<>();
        if (versions.isEmpty()) {
            return granted;
        }
        AttendanceResults api = attendance.getIfAvailable();
        if (api == null) {
            throw ApiException.conflict("attendance-unavailable", "Time & Attendance cannot grant the close holds");
        }
        for (AttVersion v : versions) {
            HoldOutcome o = api.acquireHold(v.attPeriodId(), v.resultVersion(), runId, v.employmentId());
            if (!o.granted() || o.hold() == null) {
                for (Granted g : granted) {
                    releaseQuietly(api, g.version(), runId, "WITHDRAWN");
                }
                throw ApiException.conflict("hold-refused", "T&A refused the close hold of attendance version "
                        + v.resultVersion() + ": " + o.refusalCode() + (o.message() == null ? "" : " - "
                                + o.message()));
            }
            granted.add(new Granted(v, o.hold().id()));
        }
        return granted;
    }

    /** Releases the holds granted by a submit that could not complete (compensation). */
    void undo(UUID runId, List<Granted> granted) {
        AttendanceResults api = attendance.getIfAvailable();
        if (api == null) {
            return;
        }
        for (Granted g : granted) {
            releaseQuietly(api, g.version(), runId, "WITHDRAWN");
        }
    }

    /**
     * Releases every ACTIVE hold of the run through T&amp;A with the reason (REJECTED, WITHDRAWN, CANCELLED,
     * REOPEN_REQUESTED) and mirrors it. A hold T&amp;A no longer knows is mirrored as released too.
     */
    void release(RunRow run, String reason) {
        List<AttVersion> active = tx.execute(s -> store.attVersions(run.id(), true).stream()
                .filter(v -> "ACTIVE".equals(v.holdStatus())).toList());
        if (active == null || active.isEmpty()) {
            return;
        }
        AttendanceResults api = attendance.getIfAvailable();
        for (AttVersion v : active) {
            if (api != null) {
                HoldOutcome o = api.releaseHold(v.attPeriodId(), run.id(), reason, v.employmentId());
                if (!o.granted() && !"hold-not-found".equals(o.refusalCode())) {
                    throw ApiException.conflict("hold-release-refused", "T&A refused to release the hold of"
                            + " attendance version " + v.resultVersion() + ": " + o.refusalCode());
                }
            }
            tx.executeWithoutResult(s -> store.holdsReleased(run.id(), v.attResultId(), reason));
        }
    }

    /** Tells T&amp;A the run's new status (APPROVED locks, UNLOCKED reopens); after Payroll's commit. */
    void deliver(UUID eventId, UUID runId, String status, List<AttVersion> versions) {
        PayrollInbound in = inbound.getIfAvailable();
        if (in == null) {
            return;
        }
        List<PayrollInbound.HeldVersion> held = versions.stream()
                .map(v -> new PayrollInbound.HeldVersion(v.attPeriodId(), v.resultVersion(), v.employmentId()))
                .toList();
        try {
            in.deliver(new PayrollInbound.PayrollRunStatusChanged(eventId, runId, status, held));
        } catch (RuntimeException e) {
            // the outbox row stays the durable record; T&A reconciles from it (ADR-0028)
            log.warn("Delivering run {} {} to T&A failed: {}", runId, status, e.getMessage());
        }
    }

    private void releaseQuietly(AttendanceResults api, AttVersion v, UUID runId, String reason) {
        try {
            api.releaseHold(v.attPeriodId(), runId, reason, v.employmentId());
        } catch (RuntimeException e) {
            log.warn("Releasing the hold of run {} on period {} failed: {}", runId, v.attPeriodId(), e.getMessage());
        }
    }
}
