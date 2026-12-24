package vn.yourhrm.attendance.internal.application.signoff;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.ess.AttendanceEssService;
import vn.yourhrm.attendance.internal.application.timesheet.CorrectionService;
import vn.yourhrm.attendance.internal.application.timesheet.CorrectionService.RequestInput;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.period.AttendancePeriodStore;
import vn.yourhrm.attendance.internal.infra.period.AttendancePeriodStore.Period;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.Confirmation;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.PeriodRef;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The employee's optional confirmation of the monthly timesheet in ESS (BR-ATT-077). When the legal entity enables it
 * ({@value SignoffCatalogues#SETTING_CONFIRM_ENABLED}), an employee answers for an attendance period that is OPEN or
 * IN_REVIEW, from the period's last day for {@value SignoffCatalogues#SETTING_CONFIRM_WINDOW_DAYS} days (0 = until
 * it is closed): CONFIRMED, or DISPUTED with a comment and/or day corrections, each of which is filed as a correction
 * request (BR-ATT-036, workflow {@code att.ATT_CORRECTION}) and blocks the close as PENDING_CORRECTION until decided.
 * The answer can be changed while the window is open. Not answering never blocks anything.
 */
@Service
public class TimesheetConfirmationService {

    public record Dispute(LocalDate workDate, String correctionType, java.time.Instant requestedIn,
            java.time.Instant requestedOut, String requestedCode, String reasonText) {
    }

    public record AnswerInput(UUID employmentId, String action, String comment, List<Dispute> disputes) {
    }

    /** One period as the employee sees it: whether it can be answered now and the current answer. */
    public record MyPeriod(UUID periodId, LocalDate periodStart, LocalDate periodEnd, String periodStatus,
            boolean enabled, LocalDate windowFrom, LocalDate windowTo, boolean open, String answer, String comment,
            List<UUID> correctionIds, java.time.Instant answeredAt, java.time.Instant disputeClosedAt,
            String disputeCloseReason) {
    }

    private final SignoffStore store;
    private final AttendancePeriodStore periods;
    private final PunchStore punches;
    private final CorrectionService corrections;
    private final Settings settings;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final ObjectProvider<AttendanceEssService> me;
    private final vn.yourhrm.attendance.internal.application.notify.Dev4R2Notifications notices; // Dev4 ta-p2-r2

    public TimesheetConfirmationService(SignoffStore store, AttendancePeriodStore periods, PunchStore punches,
            CorrectionService corrections, Settings settings, AuthorizationService authz, BusinessClock clock,
            ObjectProvider<AttendanceEssService> me,
            vn.yourhrm.attendance.internal.application.notify.Dev4R2Notifications notices) {
        this.notices = notices;
        this.store = store;
        this.periods = periods;
        this.punches = punches;
        this.corrections = corrections;
        this.settings = settings;
        this.authz = authz;
        this.clock = clock;
        this.me = me;
    }

    /** My attendance periods of the last three months with their confirmation state. */
    @AttTransactional(readOnly = true)
    public List<MyPeriod> mine(UUID requestedEmployment) {
        UUID e = me.getObject().employment(requestedEmployment);
        LocalDate today = clock.today();
        PunchStore.Placement p = punches.placement(e, today).orElseThrow(() -> ApiException.notFound("Employment", e));
        List<MyPeriod> out = new ArrayList<>();
        for (PeriodRef r : store.periods(p.legalEntityId(), today.minusMonths(3), today)) {
            out.add(view(e, p.legalEntityId(), r.id(), r.periodStart(), r.periodEnd(), r.status()));
        }
        return out;
    }

    /** Confirms or disputes my timesheet of the period. */
    @AttTransactional
    public MyPeriod answer(UUID periodId, AnswerInput in) {
        UUID e = me.getObject().employment(in.employmentId());
        Period period = periods.find(periodId).orElseThrow(() -> ApiException.notFound("Attendance period", periodId));
        PunchStore.Placement p = punches.placement(e, period.periodEnd())
                .orElseThrow(() -> ApiException.notFound("Employment", e));
        if (!p.legalEntityId().equals(period.legalEntityId())) {
            throw ApiException.notFound("Attendance period", periodId);
        }
        if (!authz.can(AttendancePermissions.TIMESHEET_CONFIRM, new AuthorizationTarget.Employee(e,
                p.legalEntityId(), p.orgUnitId(), p.locationId()), period.periodEnd())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "You may not confirm this timesheet");
        }
        MyPeriod state = view(e, p.legalEntityId(), period.id(), period.periodStart(), period.periodEnd(),
                period.status());
        if (!state.enabled()) {
            throw ApiException.conflict("confirmation-disabled", "Timesheet confirmation is not enabled");
        }
        if (!state.open()) {
            throw ApiException.conflict("confirmation-window-closed", "The period cannot be confirmed now (window "
                    + state.windowFrom() + " - " + (state.windowTo() == null ? "close" : state.windowTo())
                    + ", period " + period.status() + ")");
        }
        String action = in.action() == null ? "" : in.action().strip().toUpperCase(Locale.ROOT);
        String comment = in.comment() == null || in.comment().isBlank() ? null : in.comment().strip();
        List<Dispute> disputes = in.disputes() == null ? List.of() : in.disputes();
        List<UUID> ids = new ArrayList<>();
        switch (action) {
            case "CONFIRM" -> {
                if (!disputes.isEmpty()) {
                    throw ApiException.unprocessable("confirm-with-disputes", "A confirmation carries no disputes");
                }
            }
            case "DISPUTE" -> {
                if (comment == null && disputes.isEmpty()) {
                    throw ApiException.unprocessable("dispute-details-required",
                            "A dispute needs a comment or at least one day to correct");
                }
                for (Dispute d : disputes) {
                    if (d.workDate() == null || d.workDate().isBefore(period.periodStart())
                            || d.workDate().isAfter(period.periodEnd())) {
                        throw ApiException.unprocessable("dispute-outside-period",
                                "A disputed day lies in the period");
                    }
                    ids.add(corrections.request(e, new RequestInput(d.workDate(), d.correctionType(), d.requestedIn(),
                            d.requestedOut(), d.requestedCode(), "TIMESHEET_DISPUTE",
                            d.reasonText() == null || d.reasonText().isBlank() ? comment : d.reasonText(),
                            List.of())).id());
                }
            }
            default -> throw ApiException.unprocessable("invalid-action", "The action is CONFIRM or DISPUTE");
        }
        store.upsertConfirmation(period.id(), e, p.legalEntityId(), p.orgUnitId(),
                "CONFIRM".equals(action) ? "CONFIRMED" : "DISPUTED", comment, ids);
        // Dev4 ta-p2-r2 (D-ta-dev4-08): the totals answered on, to detect a later recalculation that changes them
        store.setConfirmationSummary(period.id(), e, store.summaries(period.id(), p.legalEntityId(),
                period.periodStart(), period.periodEnd(), e, null).getOrDefault(e, "{}"));
        return view(e, p.legalEntityId(), period.id(), period.periodStart(), period.periodEnd(), period.status());
    }

    /** HR: the answers of a period in the caller's timesheet view scope. */
    @AttTransactional(readOnly = true)
    public List<Confirmation> ofPeriod(UUID periodId) {
        Period period = periods.find(periodId).orElseThrow(() -> ApiException.notFound("Attendance period", periodId));
        return withClosedByNames(store.confirmations(period.id(), authz.scopeFor(AttendancePermissions.TIMESHEET_VIEW,
                period.periodEnd()))); // Dev4 ta-p2-r4: names of the HR users who closed disputes
    }

    private MyPeriod view(UUID employmentId, UUID legalEntityId, UUID periodId, LocalDate start, LocalDate end,
            String status) {
        Settings.Scope scope = new Settings.Scope(legalEntityId, null);
        boolean enabled = settings.booleanValue(SignoffCatalogues.SETTING_CONFIRM_ENABLED, scope, end);
        long window = settings.longValue(SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, scope, end);
        LocalDate windowTo = window <= 0 ? null : end.plusDays(window);
        LocalDate today = clock.today();
        Confirmation c = store.confirmation(periodId, employmentId).orElse(null);
        // Dev4 ta-p2-r2 (D-ta-dev4-08): a timesheet to confirm again stays answerable until the period is closed
        boolean reconfirm = c != null && "RECONFIRM_REQUIRED".equals(c.status());
        boolean open = enabled && ("OPEN".equals(status) || "IN_REVIEW".equals(status)) && !today.isBefore(end)
                && (windowTo == null || !today.isAfter(windowTo) || reconfirm);
        return new MyPeriod(periodId, start, end, status, enabled, end, windowTo, open,
                c == null ? null : c.status(), c == null ? null : c.comment(),
                c == null ? List.of() : c.correctionIds(), c == null ? null : c.answeredAt(),
                c == null ? null : c.disputeClosedAt(), c == null ? null : c.disputeCloseReason());
    }

    // Dev4 ta-p2-r2 (D-ta-dev4-08) ------------------------------------------------------------------------------

    /** How far back a period end may lie for its window notice (a missed night is caught up). */
    static final int WINDOW_NOTICE_LOOKBACK_DAYS = 31;

    /**
     * Tells each employee with days in an OPEN / IN_REVIEW period whose confirmation window is open today (the legal
     * entity enabled confirmation) that they may confirm it; once per period and employee
     * ({@code att.timesheet_confirm_notice}). Called by the nightly job (system actor). Returns the notices sent.
     */
    @AttTransactional
    public int notifyOpenWindows(LocalDate today) {
        int sent = 0;
        for (PeriodRef r : store.endedOpenPeriods(today.minusDays(WINDOW_NOTICE_LOOKBACK_DAYS), today)) {
            Settings.Scope scope = new Settings.Scope(r.legalEntityId(), null);
            if (!settings.booleanValue(SignoffCatalogues.SETTING_CONFIRM_ENABLED, scope, r.periodEnd())) {
                continue;
            }
            long window = settings.longValue(SignoffCatalogues.SETTING_CONFIRM_WINDOW_DAYS, scope, r.periodEnd());
            LocalDate windowTo = window <= 0 ? null : r.periodEnd().plusDays(window);
            if (windowTo != null && today.isAfter(windowTo)) {
                continue;
            }
            for (UUID e : store.recordWindowNotices(r.id(), r.legalEntityId(), r.periodStart(), r.periodEnd())) {
                notices.confirmWindowOpen(r.id(), e, r.periodStart(), r.periodEnd(), windowTo);
                sent++;
            }
        }
        return sent;
    }
    // end Dev4 ta-p2-r2

    // Dev4 ta-p2-r3 (D-ta-r2-dev4-02) ----------------------------------------------------------------------------

    /**
     * HR closes a DISPUTED answer that filed no correction request (a comment only), with a reason, while the period
     * is OPEN / IN_REVIEW: such a dispute has no workflow to decide it, and until it is closed it counts as an open
     * dispute that blocks the manager sign-off of the unit (409 {@code open-disputes}). Audited
     * ({@code CLOSE_TIMESHEET_DISPUTE}); the employee is told. A new answer of the employee reopens the question.
     */
    @AttTransactional
    public Confirmation closeDispute(UUID confirmationId, String reason) {
        Confirmation c = store.confirmationForUpdate(confirmationId)
                .orElseThrow(() -> ApiException.notFound("Timesheet confirmation", confirmationId));
        String r = reason == null ? "" : reason.strip();
        if (r.isEmpty()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        if (r.length() > 1000) {
            throw ApiException.unprocessable("reason-too-long", "The reason has at most 1000 characters");
        }
        Period period = periods.find(c.periodId())
                .orElseThrow(() -> ApiException.notFound("Attendance period", c.periodId()));
        if (!authz.can(AttendancePermissions.TIMESHEET_DISPUTE_CLOSE, new AuthorizationTarget.Employee(
                c.employmentId(), c.legalEntityId(), c.orgUnitId(), null), period.periodEnd())) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "The employee is outside your scope");
        }
        if (!"OPEN".equals(period.status()) && !"IN_REVIEW".equals(period.status())) {
            throw ApiException.conflict("period-frozen", "The attendance period is " + period.status());
        }
        if (!"DISPUTED".equals(c.status())) {
            throw ApiException.conflict("not-disputed", "The timesheet is " + c.status());
        }
        if (!c.correctionIds().isEmpty()) {
            throw ApiException.conflict("dispute-has-corrections", "The dispute filed correction requests: it is "
                    + "settled by deciding them");
        }
        if (c.disputeClosedAt() != null || !store.closeDispute(c.id(), r)) {
            throw ApiException.conflict("dispute-already-closed", "The dispute is already closed");
        }
        audit.getObject().record(new vn.yourhrm.core.api.AuditLog.BusinessAction("CLOSE_TIMESHEET_DISPUTE", "att",
                "timesheet_confirmation", c.id(), c.legalEntityId(), java.util.Map.of("periodId",
                        c.periodId().toString(), "employmentId", c.employmentId().toString(), "reason", r)));
        notices.disputeClosed(c.id(), c.employmentId(), period.periodStart(), period.periodEnd());
        return withClosedByNames(List.of(store.confirmation(c.periodId(), c.employmentId()).orElseThrow())).get(0);
    }

    /** Dev4 ta-p2-r3: Core's audit log, field-injected to keep the constructor unchanged. */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<vn.yourhrm.core.api.AuditLog> audit;
    // end Dev4 ta-p2-r3

    // Dev4 ta-p2-r4 (D-ta-r3-dev4-02) ----------------------------------------------------------------------------

    /** Core's user directory (display names of the HR users who closed a dispute), field-injected. */
    @org.springframework.beans.factory.annotation.Autowired
    private ObjectProvider<vn.yourhrm.shared.auth.api.spi.TenantUserDirectory> users;

    /**
     * Fills {@code disputeClosedByName} (display name, else login) of the closed disputes; unknown users or a missing
     * directory leave it null (the screen then shows the closure without a name).
     */
    private List<Confirmation> withClosedByNames(List<Confirmation> rows) {
        java.util.Set<UUID> ids = new java.util.HashSet<>();
        rows.forEach(r -> {
            if (r.disputeClosedBy() != null) {
                ids.add(r.disputeClosedBy());
            }
        });
        var dir = ids.isEmpty() || users == null ? null : users.getIfAvailable();
        if (dir == null) {
            return rows;
        }
        java.util.Map<UUID, String> names = new java.util.HashMap<>();
        for (var u : dir.findAll(vn.yourhrm.shared.common.tenancy.TenantContext.current().tenantId(), ids)) {
            String n = u.displayName() != null && !u.displayName().isBlank() ? u.displayName() : u.login();
            names.put(u.userAccountId(), n);
        }
        return rows.stream().map(r -> r.disputeClosedBy() == null ? r : r.withClosedByName(names.get(r.disputeClosedBy())))
                .toList();
    }
    // end Dev4 ta-p2-r4
}
