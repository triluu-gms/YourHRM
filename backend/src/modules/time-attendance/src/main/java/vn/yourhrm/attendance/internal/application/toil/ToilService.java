package vn.yourhrm.attendance.internal.application.toil;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.policy.PolicyResolver;
import vn.yourhrm.attendance.internal.application.policy.PolicyResolver.Resolved;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules;
import vn.yourhrm.attendance.internal.domain.policy.PolicyRules.Toil;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules.Draw;
import vn.yourhrm.attendance.internal.domain.toil.ToilRules.Lot;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore.Placement;
import vn.yourhrm.attendance.internal.infra.overtime.OvertimeStore.RequestRow;
import vn.yourhrm.attendance.internal.infra.toil.ToilStore;
import vn.yourhrm.attendance.internal.infra.toil.ToilStore.Holder;
import vn.yourhrm.attendance.internal.infra.toil.ToilStore.NewTxn;
import vn.yourhrm.attendance.internal.infra.toil.ToilStore.Txn;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * Time off in lieu instead of overtime pay (BR-ATT-050, Dev3 ta-p2), under the TOIL policy set of the employment
 * (BR-ATT-083; without one TOIL is not allowed).
 * <ul>
 *   <li>Choice: an overtime request in DRAFT or PENDING is switched to {@code comp_choice = TOIL} by the employee
 *       (ESS, {@code att.overtime.consent}) or the planner ({@code att.overtime.request}).</li>
 *   <li>Earning: when the day's overtime result is computed, the paid minutes of the approved TOIL requests (per
 *       category) are stored as {@code overtime_result.toil_minutes} and left out of OT_HOURS; the lot of the work date
 *       x category is credited minutes x the policy's ratio ({@link #syncDay}, EARN delta rows).</li>
 *   <li>Taking: an approved leave of the TOIL leave type draws its minutes (days x {@code minutesPerDay}) first-in
 *       first-out ({@link #takeLeave}).</li>
 *   <li>Expiry ({@link #expire}, nightly) and termination ({@link #settleTermination}, leaver early close): a lot's
 *       remainder is PAY (handed to Payroll as OT_HOURS of the lot's category, dated on the movement) or FORFEIT.</li>
 * </ul>
 */
@Service
public class ToilService {

    private static final Logger log = LoggerFactory.getLogger(ToilService.class);
    private static final int DEFAULT_MINUTES_PER_DAY = 480;

    public record BalanceView(UUID employmentId, LocalDate asOf, int availableMin, BigDecimal availableDays,
            int minutesPerDay, boolean allowed, UUID policySetId, List<Lot> lots) {
    }

    public record AdjustInput(int minutes, String reason, LocalDate lotWorkDate, String category) {
    }

    public record RunResult(LocalDate asOf, int employments, int lots, int paidOtMinutes, int forfeitedMinutes) {
    }

    private final ToilStore store;
    private final OvertimeStore overtime;
    private final PolicyResolver policies;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;

    public ToilService(ToilStore store, OvertimeStore overtime, PolicyResolver policies, AuthorizationService authz,
            AuditLog audit, BusinessClock clock) {
        this.store = store;
        this.overtime = overtime;
        this.policies = policies;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
    }

    // =========================================================================================== choice

    /** PAY or TOIL for one overtime request (DRAFT or PENDING); TOIL needs a TOIL policy set that allows it. */
    @AttTransactional
    public RequestRow choose(UUID requestId, String choice) {
        RequestRow r = overtime.requestForUpdate(requestId)
                .orElseThrow(() -> ApiException.notFound("Overtime request", requestId));
        Placement p = placement(r.employmentId(), r.workDate());
        AuthorizationTarget target = new AuthorizationTarget.Employee(r.employmentId(), p.legalEntityId(),
                p.orgUnitId(), p.locationId());
        if (!authz.can(AttendancePermissions.OVERTIME_REQUEST, target, r.workDate())
                && !authz.can(AttendancePermissions.OVERTIME_CONSENT, target, r.workDate())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "Employment " + r.employmentId() + " is outside your data scope");
        }
        String c = choice == null ? "" : choice.strip().toUpperCase(Locale.ROOT);
        if (!Set.of("PAY", "TOIL").contains(c)) {
            throw ApiException.unprocessable("invalid-comp-choice", "compChoice must be PAY or TOIL");
        }
        if (!Set.of("DRAFT", "PENDING").contains(r.status())) {
            throw ApiException.conflict("overtime-request-final",
                    "The compensation can be chosen only before the approval (the request is " + r.status() + ")");
        }
        if ("TOIL".equals(c) && !toil(r.employmentId(), r.workDate()).map(t -> t.rules().allowed()).orElse(false)) {
            throw ApiException.unprocessable("toil-not-allowed",
                    "No TOIL policy allows time off in lieu for this employee on " + r.workDate());
        }
        if (!c.equals(r.compChoice())) {
            overtime.setCompChoice(requestId, c);
            audit.record(new BusinessAction("COMP_CHOICE", "att", "overtime_request", requestId, r.legalEntityId(),
                    Map.of("workDate", r.workDate().toString(), "compChoice", c)));
        }
        return overtime.request(requestId).orElseThrow();
    }

    // ========================================================================================== earning

    /**
     * Brings the TOIL of one employment x work date in line with the overtime result just written: the TOIL minutes
     * per category (paid minutes of approved TOIL requests) go to {@code overtime_result.toil_minutes}, and each lot of
     * the day gets an EARN delta up to credited = minutes x ratio. Called by {@code OvertimeResults} in its
     * transaction, never for a day of a closed period.
     */
    public void syncDay(UUID employmentId, UUID legalEntityId, LocalDate workDate, Map<String, Integer> toilOtMinutes) {
        store.setResultToil(employmentId, workDate, toilOtMinutes);
        Set<String> cats = new HashSet<>(toilOtMinutes.keySet());
        cats.addAll(store.earnedCategories(employmentId, workDate));
        if (cats.isEmpty()) {
            return;
        }
        store.lock(employmentId);
        Optional<Resolved<Toil>> policy = toil(employmentId, workDate);
        Toil rules = policy.map(Resolved::rules).orElse(null);
        for (String c : cats) {
            int ot = toilOtMinutes.getOrDefault(c, 0);
            int credited = rules == null ? ot : ToilRules.credit(ot, rules.ratioOf(c));
            int[] earned = store.earned(employmentId, workDate, c);
            if (earned[0] != credited || earned[1] != ot) {
                store.insert(new NewTxn(employmentId, legalEntityId, workDate, c, "EARN", credited - earned[0],
                        ot - earned[1], workDate, ToilRules.expiry(workDate, rules == null ? null
                                : rules.expiryMonths()), null, policy.map(Resolved::setId).orElse(null), null,
                        null));
            }
        }
    }

    // =========================================================================================== taking

    /** Minutes available on {@code asOf} (lots not expired). */
    public int availableMin(UUID employmentId, LocalDate asOf) {
        return store.lots(employmentId).stream().filter(l -> l.remainingMin() > 0 && !l.expiredOn(asOf))
                .mapToInt(Lot::remainingMin).sum();
    }

    /** Days available on {@code asOf} at the policy's minutes per day (TOIL leave check). */
    public BigDecimal availableDays(UUID employmentId, LocalDate asOf) {
        return ToilRules.daysOf(availableMin(employmentId, asOf), minutesPerDay(employmentId, asOf));
    }

    /**
     * Draws an approved TOIL leave (idempotent per request): {@code days} x minutes per day, oldest lots first. When
     * the lots no longer cover it (balance changed since the submit), the rest is drawn from the newest lot, which
     * goes below zero, and a warning is logged.
     */
    public void takeLeave(UUID leaveRequestId, UUID employmentId, UUID legalEntityId, LocalDate startDate,
            BigDecimal days) {
        if (store.taken(leaveRequestId)) {
            return;
        }
        store.lock(employmentId);
        int minutes = ToilRules.minutesOfDays(days, minutesPerDay(employmentId, startDate));
        if (minutes <= 0) {
            return;
        }
        List<Lot> lots = store.lots(employmentId);
        List<Draw> draws = new ArrayList<>(ToilRules.fifo(lots, minutes, startDate));
        int drawn = draws.stream().mapToInt(Draw::minutes).sum();
        if (drawn < minutes) {
            Lot newest = lots.isEmpty() ? null : lots.getLast();
            log.warn("TOIL leave {} exceeds the balance by {} min", leaveRequestId, minutes - drawn);
            draws.add(newest == null
                    ? new Draw(startDate, "OT-WD", minutes - drawn, 0, null)
                    : new Draw(newest.workDate(), newest.category(), minutes - drawn, 0, newest.expiresOn()));
        }
        for (Draw d : draws) {
            store.insert(new NewTxn(employmentId, legalEntityId, d.workDate(), d.category(), "TAKE", -d.minutes(),
                    -d.otMinutes(), startDate, null, null, null, leaveRequestId, null));
        }
    }

    /**
     * Gives back the minutes of a cancelled or shortened TOIL leave (BR-ATT-066 x BR-ATT-050, integration): the request
     * keeps {@code keepDays} x minutes per day, the rest returns to the lots it was drawn from, newest lot first, as
     * ADJUST rows tied to the request. Idempotent: what the request holds is its TAKE rows net of earlier returns.
     * Returns the minutes given back.
     */
    public int returnLeave(UUID leaveRequestId, UUID employmentId, UUID legalEntityId, LocalDate startDate,
            BigDecimal keepDays, String reason) {
        store.lock(employmentId);
        java.util.Map<String, int[]> held = new java.util.LinkedHashMap<>();
        java.util.Map<String, Txn> lotOf = new java.util.HashMap<>();
        for (Txn t : store.forRequest(leaveRequestId)) {
            String k = t.lotWorkDate() + "|" + t.category();
            int[] h = held.computeIfAbsent(k, x -> new int[2]);
            h[0] -= t.quantityMin();
            h[1] -= t.otMinutes();
            lotOf.putIfAbsent(k, t);
        }
        int total = held.values().stream().mapToInt(h -> h[0]).sum();
        int keep = keepDays == null || keepDays.signum() <= 0 ? 0
                : ToilRules.minutesOfDays(keepDays, minutesPerDay(employmentId, startDate));
        int back = total - keep;
        int returned = 0;
        for (var e : held.entrySet()) {
            if (back <= 0) {
                break;
            }
            int[] h = e.getValue();
            int m = Math.min(h[0], back);
            if (m <= 0) {
                continue;
            }
            int ot = h[0] == 0 ? 0 : Math.round((float) h[1] * m / h[0]);
            Txn lot = lotOf.get(e.getKey());
            store.insert(new NewTxn(employmentId, legalEntityId, lot.lotWorkDate(), lot.category(), "ADJUST", m, ot,
                    clock.today(), null, null, null, leaveRequestId,
                    reason == null || reason.isBlank() ? "TOIL leave cancelled / shortened" : reason));
            back -= m;
            returned += m;
        }
        return returned;
    }

    // ================================================================================ expiry / termination

    /** Pays out or forfeits the remainder of every lot expired before {@code asOf} (nightly, all employments). */
    @AttTransactional
    public RunResult expire(LocalDate asOf) {
        require(AttendancePermissions.TOIL_MANAGE, null);
        return systemExpire(asOf);
    }

    /** {@link #expire} without a user check (nightly job, system actor). */
    @AttTransactional
    public RunResult systemExpire(LocalDate asOf) {
        int employments = 0;
        int lots = 0;
        int paid = 0;
        int forfeited = 0;
        for (Holder h : store.withExpiredLots(asOf)) {
            store.lock(h.employmentId());
            employments++;
            for (Lot l : store.lots(h.employmentId())) {
                if (l.remainingMin() <= 0 || !l.expiredOn(asOf)) {
                    continue;
                }
                String action = toil(h.employmentId(), l.expiresOn()).map(t -> t.rules().expiryAction())
                        .orElse("PAY");
                Draw d = ToilRules.all(l);
                store.insert(new NewTxn(h.employmentId(), h.legalEntityId(), l.workDate(), l.category(), "EXPIRE",
                        -d.minutes(), -d.otMinutes(), asOf, null, action, null, null, null));
                lots++;
                if ("PAY".equals(action)) {
                    paid += d.otMinutes();
                } else {
                    forfeited += d.minutes();
                }
            }
        }
        return new RunResult(asOf, employments, lots, paid, forfeited);
    }

    /**
     * Settles the TOIL of a leaver on the last working day (idempotent: a settled employment has no remainder): each
     * lot's remainder is PAY or FORFEIT per the policy's termination action, dated {@code lastWorkingDay} so the
     * leaver's early-close result carries the paid hours.
     */
    public int settleTermination(UUID employmentId, LocalDate lastWorkingDay) {
        return settleTermination(employmentId, lastWorkingDay, 0);
    }

    // Dev3 ta-p2-r3 (D-ta-r2-dev3-03): the settlement may keep a reserve for pending TOIL leave up to the LWD
    /**
     * {@link #settleTermination(UUID, LocalDate)} leaving {@code reservedMin} on the lots a TOIL leave would draw first
     * (oldest first, as {@link #takeLeave}); 0 = every remainder.
     */
    public int settleTermination(UUID employmentId, LocalDate lastWorkingDay, int reservedMin) {
        List<Lot> lots = store.lots(employmentId);
        if (settleable(lots, reservedMin, lastWorkingDay) <= 0) {
            return 0;
        }
        store.lock(employmentId);
        lots = store.lots(employmentId);
        Map<String, Draw> kept = reserve(lots, reservedMin, lastWorkingDay);
        Placement p = placement(employmentId, lastWorkingDay);
        String action = toil(employmentId, lastWorkingDay).map(t -> t.rules().terminationAction()).orElse("PAY");
        int paid = 0;
        for (Lot l : lots) {
            if (l.remainingMin() <= 0) {
                continue;
            }
            Draw all = ToilRules.all(l);
            Draw keep = kept.get(l.workDate() + "|" + l.category());
            int minutes = all.minutes() - (keep == null ? 0 : keep.minutes());
            int ot = Math.max(0, all.otMinutes() - (keep == null ? 0 : keep.otMinutes()));
            if (minutes <= 0) {
                continue;
            }
            store.insert(new NewTxn(employmentId, p.legalEntityId(), l.workDate(), l.category(), "TERMINATE",
                    -minutes, -ot, lastWorkingDay, null, action, null, null, null));
            paid += "PAY".equals(action) ? ot : 0;
        }
        return paid;
    }

    /** Minutes the settlement would take: every positive remainder less the reserve. */
    private static int settleable(List<Lot> lots, int reservedMin, LocalDate lastWorkingDay) {
        int left = lots.stream().filter(l -> l.remainingMin() > 0).mapToInt(Lot::remainingMin).sum();
        int kept = reserve(lots, reservedMin, lastWorkingDay).values().stream().mapToInt(Draw::minutes).sum();
        return left - kept;
    }

    /** The part of each lot kept for pending TOIL leave: {@code reservedMin} drawn first-in first-out. */
    private static Map<String, Draw> reserve(List<Lot> lots, int reservedMin, LocalDate asOf) {
        Map<String, Draw> out = new java.util.HashMap<>();
        if (reservedMin <= 0) {
            return out;
        }
        for (Draw d : ToilRules.fifo(lots, reservedMin, asOf)) {
            out.put(d.workDate() + "|" + d.category(), d);
        }
        return out;
    }

    /** Whether the TOIL of the employment was settled for its termination, and on which last working day. */
    public Optional<LocalDate> settledOn(UUID employmentId) {
        return store.settledOn(employmentId);
    }

    /** Minutes per day of the employment's TOIL policy on {@code date} (480 without one). */
    public int minutesPerDayOf(UUID employmentId, LocalDate date) {
        return minutesPerDay(employmentId, date);
    }
    // end Dev3 ta-p2-r3

    /** {@link #settleTermination} for HR ({@code att.toil.manage}), e.g. a leaver closed with the period. */
    @AttTransactional
    public BalanceView settle(UUID employmentId, LocalDate lastWorkingDay) {
        require(AttendancePermissions.TOIL_MANAGE, employmentId);
        settleTermination(employmentId, lastWorkingDay);
        audit.record(new BusinessAction("TOIL_SETTLE", "att", "toil_ledger", employmentId,
                placement(employmentId, lastWorkingDay).legalEntityId(),
                Map.of("lastWorkingDay", lastWorkingDay.toString())));
        return balanceOf(employmentId, lastWorkingDay);
    }

    // Dev3 ta-p2-r2 (D-ta-dev3-11): automatic settlement when People reports the termination

    /** What the automatic settlement on {@code people.EmployeeTerminated} did. */
    public enum AutoSettle { NOTHING_LEFT, SETTLED, DEFERRED_PERIOD_CLOSED, NO_PLACEMENT }

    /**
     * Settles the TOIL left of a leaver on the last working day, as {@link #settleTermination} (PAY or FORFEIT per the
     * TOIL policy's termination action; PAY dated {@code lastWorkingDay}, so the leaver's early-close or the period
     * result carries the hours). No user check: called from T&amp;A's inbox for {@code people.EmployeeTerminated}.
     * When the last working day lies in a CLOSED / LOCKED period the payout could not reach Payroll any more: nothing is
     * written, an audit entry records it and HR settles by hand (the period checklist shows TOIL_UNSETTLED). Idempotent:
     * a settled employment has nothing left.
     */
    @AttTransactional
    public AutoSettle autoSettleTermination(UUID employmentId, LocalDate lastWorkingDay) {
        return autoSettleTermination(employmentId, lastWorkingDay, 0, "people.EmployeeTerminated");
    }

    /**
     * {@link #autoSettleTermination(UUID, LocalDate)} keeping {@code reservedMin} on the oldest lots for the TOIL leave
     * requests still PENDING on days up to the last working day (Dev3 ta-p2-r3, D-ta-r2-dev3-03): their approval can
     * still draw them; a rejection / withdrawal settles them later ({@code ToilLeaverLeaves}). Nothing to settle beyond
     * the reserve = NOTHING_LEFT, without an audit entry (a redelivered event leaves no trace).
     */
    @AttTransactional
    public AutoSettle autoSettleTermination(UUID employmentId, LocalDate lastWorkingDay, int reservedMin,
            String trigger) {
        store.lock(employmentId);
        if (settleable(store.lots(employmentId), reservedMin, lastWorkingDay) <= 0) {
            return AutoSettle.NOTHING_LEFT;
        }
        Placement p = overtime.placement(employmentId, lastWorkingDay).orElse(null);
        if (p == null) {
            log.warn("TOIL of a terminated employment not settled: no assignment on its last working day");
            return AutoSettle.NO_PLACEMENT;
        }
        if (overtime.frozen(p.legalEntityId(), lastWorkingDay)) {
            audit.record(new BusinessAction("TOIL_SETTLE_DEFERRED", "att", "toil_ledger", employmentId,
                    p.legalEntityId(), Map.of("lastWorkingDay", lastWorkingDay.toString(),
                            "cause", "attendance period of the last working day is closed")));
            return AutoSettle.DEFERRED_PERIOD_CLOSED;
        }
        int paid = settleTermination(employmentId, lastWorkingDay, reservedMin);
        audit.record(new BusinessAction("TOIL_AUTO_SETTLE", "att", "toil_ledger", employmentId, p.legalEntityId(),
                Map.of("lastWorkingDay", lastWorkingDay.toString(), "paidOtMinutes", String.valueOf(paid),
                        "reservedMin", String.valueOf(Math.max(0, reservedMin)),
                        "trigger", trigger)));
        return AutoSettle.SETTLED;
    }

    /** Leavers of the legal entity with a last working day in [from, to] and TOIL still left (close checklist). */
    public long unsettledLeavers(UUID legalEntityId, LocalDate from, LocalDate to, UUID employmentId) {
        return store.unsettledLeavers(legalEntityId, from, to, employmentId);
    }
    // end Dev3 ta-p2-r2

    // =========================================================================================== adjust

    /** A manual movement with a reason: positive = a new lot (no overtime behind it), negative = oldest lots first. */
    @AttTransactional
    public BalanceView adjust(UUID employmentId, AdjustInput in) {
        require(AttendancePermissions.TOIL_MANAGE, employmentId);
        if (in.reason() == null || in.reason().isBlank()) {
            throw ApiException.unprocessable("reason-required", "A TOIL adjustment needs a reason");
        }
        if (in.minutes() == 0) {
            throw ApiException.unprocessable("invalid-minutes", "minutes must not be zero");
        }
        LocalDate today = clock.today();
        Placement p = placement(employmentId, today);
        store.lock(employmentId);
        if (in.minutes() > 0) {
            LocalDate lot = in.lotWorkDate() == null ? today : in.lotWorkDate();
            String cat = in.category() == null ? "OT-WD" : in.category().strip().toUpperCase(Locale.ROOT);
            if (!PolicyRules.OT_CATEGORIES.contains(cat)) {
                throw ApiException.unprocessable("invalid-category", "Unknown overtime category " + in.category());
            }
            Integer months = toil(employmentId, lot).map(t -> t.rules().expiryMonths()).orElse(null);
            store.insert(new NewTxn(employmentId, p.legalEntityId(), lot, cat, "ADJUST", in.minutes(), 0, today,
                    ToilRules.expiry(lot, months), null, null, null, in.reason().strip()));
        } else {
            List<Draw> draws = ToilRules.fifo(store.lots(employmentId), -in.minutes(), today);
            if (draws.stream().mapToInt(Draw::minutes).sum() < -in.minutes()) {
                throw ApiException.conflict("insufficient-toil", "The TOIL balance is lower than " + -in.minutes()
                        + " min");
            }
            for (Draw d : draws) {
                store.insert(new NewTxn(employmentId, p.legalEntityId(), d.workDate(), d.category(), "ADJUST",
                        -d.minutes(), -d.otMinutes(), today, null, null, null, null, in.reason().strip()));
            }
        }
        audit.record(new BusinessAction("TOIL_ADJUST", "att", "toil_ledger", employmentId, p.legalEntityId(),
                Map.of("minutes", String.valueOf(in.minutes()), "reason", in.reason().strip())));
        return balanceOf(employmentId, today);
    }

    // ============================================================================================ reads

    @AttTransactional(readOnly = true)
    public BalanceView balance(UUID employmentId, LocalDate asOf) {
        require(AttendancePermissions.TOIL_VIEW, employmentId);
        return balanceOf(employmentId, asOf == null ? clock.today() : asOf);
    }

    /** {@link #balance} without the permission check (ESS: the caller's own employment). */
    @AttTransactional(readOnly = true)
    public BalanceView balanceOf(UUID employmentId, LocalDate asOf) {
        LocalDate d = asOf == null ? clock.today() : asOf;
        Optional<Resolved<Toil>> policy = toil(employmentId, d);
        int perDay = policy.map(t -> t.rules().minutesPerDay()).orElse(DEFAULT_MINUTES_PER_DAY);
        List<Lot> lots = store.lots(employmentId).stream().filter(l -> l.remainingMin() != 0).toList();
        int available = lots.stream().filter(l -> l.remainingMin() > 0 && !l.expiredOn(d))
                .mapToInt(Lot::remainingMin).sum();
        return new BalanceView(employmentId, d, available, ToilRules.daysOf(available, perDay), perDay,
                policy.map(t -> t.rules().allowed()).orElse(false), policy.map(Resolved::setId).orElse(null), lots);
    }

    @AttTransactional(readOnly = true)
    public List<Txn> ledger(UUID employmentId) {
        require(AttendancePermissions.TOIL_VIEW, employmentId);
        return store.ledger(employmentId);
    }

    // ========================================================================================== helpers

    private Optional<Resolved<Toil>> toil(UUID employmentId, LocalDate date) {
        return policies.toil(employmentId, date);
    }

    private int minutesPerDay(UUID employmentId, LocalDate date) {
        return toil(employmentId, date).map(t -> t.rules().minutesPerDay()).orElse(DEFAULT_MINUTES_PER_DAY);
    }

    private Placement placement(UUID employmentId, LocalDate date) {
        return overtime.placement(employmentId, date).orElseThrow(() -> ApiException.notFound("Employment",
                employmentId));
    }

    private void require(String permission, UUID employmentId) {
        LocalDate today = clock.today();
        boolean ok;
        if (employmentId == null) {
            ok = authz.hasTenantWidePermission(permission);
        } else {
            Placement p = placement(employmentId, today);
            ok = authz.can(permission, new AuthorizationTarget.Employee(employmentId, p.legalEntityId(),
                    p.orgUnitId(), p.locationId()), today);
        }
        if (!ok) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "The TOIL of this employment is outside your data scope");
        }
    }
}
