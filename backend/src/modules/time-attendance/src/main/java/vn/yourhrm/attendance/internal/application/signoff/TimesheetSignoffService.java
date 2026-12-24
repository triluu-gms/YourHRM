package vn.yourhrm.attendance.internal.application.signoff;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.internal.application.period.CloseChecklistContributor;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.period.AttendancePeriodStore;
import vn.yourhrm.attendance.internal.infra.period.AttendancePeriodStore.Period;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.Signoff;
import vn.yourhrm.attendance.internal.infra.signoff.SignoffStore.UnitState;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.core.api.Settings;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.auth.api.ScopePredicate;
import vn.yourhrm.shared.common.error.ApiException;

/**
 * Manager sign-off of the team timesheets before HR closes the period (BR-ATT-078). For an attendance period that is
 * OPEN or IN_REVIEW, a manager signs off an org unit in the {@code att.timesheet.signoff} scope; the sign-off keeps
 * what was still open (blocking exceptions, pending requests, disputes of BR-ATT-077) so HR sees what the manager
 * accepted. It can be revoked with a reason until the period is closed. When the legal entity requires it
 * ({@value SignoffCatalogues#SETTING_SIGNOFF_REQUIRED}), each org unit with days in the period and no SIGNED sign-off
 * is counted in the close checklist item SIGNOFF_MISSING (HR may waive it with a reason). This class also contributes
 * PENDING_TRIP (trips / WFH of BR-ATT-070 still pending on days of the period).
 */
@Service
public class TimesheetSignoffService implements CloseChecklistContributor {

    /** {@code openDisputes}: disputes still being handled, which block the sign-off (Dev4 ta-p2-r2, D-ta-dev4-09). */
    public record UnitView(UUID orgUnitId, int employees, int openExceptions, int openRequests, int disputed,
            Signoff signoff, long openDisputes) {
    }

    public record SignoffView(UUID periodId, String periodStatus, boolean required, List<UnitView> units) {
    }

    private final SignoffStore store;
    private final AttendancePeriodStore periods;
    private final Settings settings;
    private final AuthorizationService authz;
    private final AuditLog audit;

    public TimesheetSignoffService(SignoffStore store, AttendancePeriodStore periods, Settings settings,
            AuthorizationService authz, AuditLog audit) {
        this.store = store;
        this.periods = periods;
        this.settings = settings;
        this.authz = authz;
        this.audit = audit;
    }

    /** The org units of the period in the caller's sign-off scope and their sign-off state. */
    @AttTransactional(readOnly = true)
    public SignoffView units(UUID periodId) {
        Period p = period(periodId);
        ScopePredicate scope = authz.scopeFor(AttendancePermissions.TIMESHEET_SIGNOFF, p.periodEnd());
        Map<UUID, Signoff> signed = new LinkedHashMap<>();
        store.signoffs(p.id()).forEach(s -> signed.put(s.orgUnitId(), s));
        List<UnitView> out = new ArrayList<>();
        for (UnitState u : store.units(p.id(), p.legalEntityId(), p.periodStart(), p.periodEnd(), null)) {
            if (scope.covers(p.legalEntityId(), u.orgUnitId(), null, null)) {
                out.add(new UnitView(u.orgUnitId(), u.employees(), u.openExceptions(), u.openRequests(), u.disputed(),
                        signed.get(u.orgUnitId()), store.openDisputes(p.id(), u.orgUnitId())));
            }
        }
        return new SignoffView(p.id(), p.status(), required(p), out);
    }

    @AttTransactional
    public Signoff sign(UUID periodId, UUID orgUnitId, String comment) {
        Period p = period(periodId);
        if (orgUnitId == null) {
            throw ApiException.unprocessable("org-unit-required", "orgUnitId is required");
        }
        requireOpen(p);
        requireUnit(orgUnitId, p.periodEnd());
        UnitState state = store.units(p.id(), p.legalEntityId(), p.periodStart(), p.periodEnd(), orgUnitId).stream()
                .findFirst().orElseThrow(() -> ApiException.unprocessable("no-days",
                        "The org unit has no computed day in the period"));
        // Dev4 ta-p2-r2 (D-ta-dev4-09): no sign-off while a dispute of the unit (BR-ATT-077) is still being handled
        long openDisputes = store.openDisputes(p.id(), orgUnitId);
        if (openDisputes > 0) {
            throw new ApiException(HttpStatus.CONFLICT, "open-disputes", openDisputes + " timesheet dispute(s) of "
                    + "the org unit are still pending: decide their correction requests first",
                    Map.of("openDisputes", (Object) openDisputes));
        }
        String c = comment == null || comment.isBlank() ? null : comment.strip();
        store.sign(p.id(), p.legalEntityId(), orgUnitId, c, state);
        Signoff s = store.signoff(p.id(), orgUnitId).orElseThrow();
        // Dev4 ta-p2-r2 (D-ta-dev4-09): the figures signed on, to revoke the sign-off when a recalculation changes them
        store.setSignoffHash(s.id(), TimesheetFigureWatcher.unitHash(store, p.id(), p.legalEntityId(), orgUnitId,
                p.periodStart(), p.periodEnd()));
        audit.record(new BusinessAction("SIGN_OFF", "att", "timesheet_signoff", s.id(), p.legalEntityId(),
                Map.of("periodId", p.id().toString(), "orgUnitId", orgUnitId.toString(),
                        "openExceptions", String.valueOf(state.openExceptions()),
                        "openRequests", String.valueOf(state.openRequests()))));
        return s;
    }

    @AttTransactional
    public Signoff revoke(UUID signoffId, String reason) {
        Signoff s = store.signoff(signoffId).orElseThrow(() -> ApiException.notFound("Timesheet sign-off", signoffId));
        if (reason == null || reason.isBlank()) {
            throw ApiException.unprocessable("reason-required", "A reason is required");
        }
        Period p = period(s.periodId());
        requireOpen(p);
        requireUnit(s.orgUnitId(), p.periodEnd());
        if (!"SIGNED".equals(s.status())) {
            throw ApiException.conflict("not-signed", "The sign-off is " + s.status());
        }
        store.revoke(s.id(), reason.strip());
        audit.record(new BusinessAction("REVOKE_SIGN_OFF", "att", "timesheet_signoff", s.id(), p.legalEntityId(),
                Map.of("reason", reason.strip())));
        return store.signoff(s.id()).orElseThrow();
    }

    // -------------------------------------------------------------------------------------- close checklist

    @Override
    public Map<String, Long> items(UUID periodId, UUID legalEntityId, LocalDate from, LocalDate to,
            UUID employmentId) {
        Map<String, Long> out = new LinkedHashMap<>();
        out.put("PENDING_TRIP", store.pendingTrips(legalEntityId, employmentId, from, to));
        if (employmentId == null) {
            Period p = periods.find(periodId).orElse(null);
            if (p != null && required(p)) {
                Map<UUID, Signoff> signed = new LinkedHashMap<>();
                store.signoffs(periodId).forEach(s -> signed.put(s.orgUnitId(), s));
                long missing = store.units(periodId, legalEntityId, from, to, null).stream()
                        .filter(u -> signed.get(u.orgUnitId()) == null
                                || !"SIGNED".equals(signed.get(u.orgUnitId()).status()))
                        .count();
                out.put("SIGNOFF_MISSING", missing);
            }
        }
        return out;
    }

    // ---------------------------------------------------------------------------------------------- helpers

    private boolean required(Period p) {
        return settings.booleanValue(SignoffCatalogues.SETTING_SIGNOFF_REQUIRED,
                new Settings.Scope(p.legalEntityId(), null), p.periodEnd());
    }

    private Period period(UUID id) {
        return periods.find(id).orElseThrow(() -> ApiException.notFound("Attendance period", id));
    }

    private static void requireOpen(Period p) {
        if (!"OPEN".equals(p.status()) && !"IN_REVIEW".equals(p.status())) {
            throw ApiException.conflict("period-frozen", "The attendance period is " + p.status());
        }
    }

    private void requireUnit(UUID orgUnitId, LocalDate date) {
        if (!authz.can(AttendancePermissions.TIMESHEET_SIGNOFF, new AuthorizationTarget.OrgUnit(orgUnitId), date)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "org-unit-not-in-scope",
                    "The org unit is outside your sign-off scope");
        }
    }
}
