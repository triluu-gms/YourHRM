package vn.yourhrm.payroll.internal.application.jobs;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.AttendanceResults;
import vn.yourhrm.attendance.api.AttendanceResults.Hold;
import vn.yourhrm.attendance.api.AttendanceResults.Result;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore.MirrorRow;
import vn.yourhrm.payroll.internal.infra.jobs.PayJobStore.RunState;

/**
 * The nightly reconciliation of payroll run states with T&amp;A period states (BR-PAY-084, ADR-0019; decision P21-01).
 * T&amp;A's {@code attendance_result_hold} is the authority; Payroll compares its mirror and run status with it and only
 * reports: nothing is repaired automatically, because each drift needs a person to decide (withdraw, resubmit, unlock).
 *
 * <p>Checked: the runs of the last {@link #MONTHS_BACK} months and every SUBMITTED run, plus every ACTIVE hold of T&amp;A.
 */
@Component
class HoldReconciliation {

    /** How far back frozen runs are compared (older ones were reconciled while they were recent). */
    static final int MONTHS_BACK = 13;

    /** One drift between a run and the attendance it holds. */
    record Incident(String code, UUID runId, String runNo, String runStatus, UUID attPeriodId, UUID employmentId,
            Integer resultVersion, String detail) {
    }

    private static final Set<String> FROZEN = Set.of("APPROVED", "PAID", "CLOSED");

    private final PayJobStore store;
    private final ObjectProvider<AttendanceResults> attendance;

    HoldReconciliation(PayJobStore store, ObjectProvider<AttendanceResults> attendance) {
        this.store = store;
        this.attendance = attendance;
    }

    /** The drifts of the current tenant; empty when T&amp;A is not deployed with Payroll. */
    List<Incident> reconcile(LocalDate today) {
        AttendanceResults att = attendance.getIfAvailable();
        if (att == null) {
            return List.of();
        }
        List<Incident> out = new ArrayList<>();
        List<MirrorRow> rows = store.mirrorRows(today.withDayOfMonth(1).minusMonths(MONTHS_BACK));
        for (MirrorRow m : rows) {
            check(att, m, out);
        }
        orphans(att, out);
        return out;
    }

    private static void check(AttendanceResults att, MirrorRow m, List<Incident> out) {
        String status = m.runStatus();
        if ("SUBMITTED".equals(status)) {
            if (!"ACTIVE".equals(m.holdStatus())) {
                out.add(incident("MIRROR_NOT_ACTIVE", m, "the run is SUBMITTED but its mirror hold is "
                        + m.holdStatus()));
                return;
            }
            Optional<Hold> hold = att.activeHold(m.attPeriodId(), m.employmentId());
            if (hold.isEmpty()) {
                out.add(incident("ATT_HOLD_MISSING", m, "T&A has no ACTIVE hold on the period"));
            } else if (!m.runId().equals(hold.get().payrollRunId())) {
                out.add(incident("ATT_HOLD_OTHER_RUN", m, "T&A's ACTIVE hold belongs to run "
                        + hold.get().payrollRunId()));
            } else if (hold.get().resultVersion() != m.resultVersion()) {
                out.add(incident("ATT_HOLD_VERSION", m, "T&A holds v" + hold.get().resultVersion()
                        + " but the run mirrors v" + m.resultVersion()));
            }
            Optional<Result> live = att.currentResult(m.attPeriodId(), m.employmentId());
            boolean current = live.isPresent() && live.get().version() == m.resultVersion()
                    && "PUBLISHED".equals(live.get().status());
            if (!current && !m.runStale()) {
                out.add(incident("PERIOD_CHANGED_NOT_STALE", m, "the period is now "
                        + live.map(r -> r.status() + " v" + r.version()).orElse("without a live result")
                        + " but the run is not marked stale"));
            }
        } else if (FROZEN.contains(status)) {
            if (!"CONSUMED".equals(m.holdStatus())) {
                out.add(incident("MIRROR_NOT_CONSUMED", m, "the run is " + status + " but its mirror hold is "
                        + m.holdStatus()));
            }
            Optional<Result> held = att.result(m.attResultId());
            if (held.isEmpty() || !"LOCKED".equals(held.get().status())) {
                out.add(incident("PERIOD_NOT_LOCKED", m, "the approved attendance version is "
                        + held.map(Result::status).orElse("missing") + " in T&A, not LOCKED"));
            }
        } else {
            if ("ACTIVE".equals(m.holdStatus())) {
                out.add(incident("MIRROR_ACTIVE_ON_IDLE_RUN", m, "the run is " + status
                        + " but its mirror hold is still ACTIVE"));
            }
            if ("UNLOCKED".equals(status)) {
                att.result(m.attResultId()).filter(r -> "LOCKED".equals(r.status())).ifPresent(r -> out.add(
                        incident("PERIOD_STILL_LOCKED", m, "the run is UNLOCKED but T&A still has v" + r.version()
                                + " LOCKED")));
            }
        }
    }

    /** ACTIVE holds of T&amp;A whose run Payroll does not have SUBMITTED. */
    private void orphans(AttendanceResults att, List<Incident> out) {
        List<Hold> holds = att.activeHolds();
        if (holds.isEmpty()) {
            return;
        }
        Map<UUID, RunState> runs = store.runs(holds.stream().map(Hold::payrollRunId).collect(Collectors.toSet()))
                .stream().collect(Collectors.toMap(RunState::id, r -> r, (a, b) -> a, LinkedHashMap::new));
        for (Hold h : holds) {
            RunState r = runs.get(h.payrollRunId());
            if (r == null) {
                out.add(new Incident("ATT_HOLD_ORPHAN", h.payrollRunId(), null, null, h.periodId(), h.employmentId(),
                        h.resultVersion(), "T&A hold " + h.id() + " is ACTIVE for a run Payroll does not know"));
            } else if (!"SUBMITTED".equals(r.status())) {
                out.add(new Incident("ATT_HOLD_ORPHAN", r.id(), r.runNo(), r.status(), h.periodId(), h.employmentId(),
                        h.resultVersion(), "T&A hold " + h.id() + " is ACTIVE but the run is " + r.status()));
            }
        }
    }

    private static Incident incident(String code, MirrorRow m, String detail) {
        return new Incident(code, m.runId(), m.runNo(), m.runStatus(), m.attPeriodId(), m.employmentId(),
                m.resultVersion(), detail);
    }
}
