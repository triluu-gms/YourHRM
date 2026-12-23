package vn.yourhrm.attendance.internal.application.trip;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.Period;
import java.time.temporal.ChronoUnit;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.UUID;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.BusinessTripApproved;
import vn.yourhrm.attendance.internal.application.EmploymentLabels;
import vn.yourhrm.attendance.internal.application.leave.LeaveEntitlements;
import vn.yourhrm.attendance.internal.application.schedule.EmploymentDaysChanged;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.attendance.internal.infra.trip.TripStore;
import vn.yourhrm.attendance.internal.infra.trip.TripStore.NewTrip;
import vn.yourhrm.attendance.internal.infra.trip.TripStore.TripRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;
import vn.yourhrm.shared.workflow.api.WorkflowService;
import vn.yourhrm.shared.workflow.api.WorkflowService.StartRequest;

/**
 * Business trips and work from home as their own requests (BR-ATT-070, T&amp;A phase 2), no longer attendance codes
 * typed by HR. A request covers whole or half days of the employment's schedule; it is checked against the employment
 * period, frozen attendance periods and overlaps (other trips / WFH and leave), then approved through Core's workflow
 * ({@code att.BUSINESS_TRIP} / {@code att.WFH}). An approved day counts as worked without punches: daily processing
 * reads it as the code CT (domestic), CTNN (overseas) or WFH ({@code TimesheetStore.approvedLeave}). An approved trip
 * (and its cancellation) publishes {@code att.BusinessTripApproved} for People's per diem. A pending request is
 * withdrawn by its employee (the Core workflow is cancelled); an approved one is cancelled with a reason by the
 * employee before the start or by HR ({@code att.trip.manage}) at any time; a LOCKED period then gets a retro delta,
 * a CLOSED one must be reopened first. Mobile check-in during a trip (policy "require check-in") is not built:
 * TA-INTEGRATE (Dev2, mobile check-in policy).
 */
@Service
public class TripService {

    static final int MAX_RANGE_DAYS = 366;

    public record TripInput(String kind, LocalDate startDate, LocalDate endDate, String startPart, String endPart,
            String destination, Boolean overseas, String countryCode, String purpose, UUID costCentreId,
            String projectCode, String reason) {
    }

    private final TripStore store;
    private final LeaveStore leave;
    private final LeaveEntitlements plans;
    private final PunchStore punches;
    private final WorkflowService workflow;
    private final AttOutbox outbox;
    private final ApplicationEventPublisher events;
    private final AuthorizationService authz;
    private final AuditLog audit;
    private final BusinessClock clock;
    private final EmploymentLabels labels;

    public TripService(TripStore store, LeaveStore leave, LeaveEntitlements plans, PunchStore punches,
            WorkflowService workflow, AttOutbox outbox, ApplicationEventPublisher events, AuthorizationService authz,
            AuditLog audit, BusinessClock clock, EmploymentLabels labels) {
        this.store = store;
        this.leave = leave;
        this.plans = plans;
        this.punches = punches;
        this.workflow = workflow;
        this.outbox = outbox;
        this.events = events;
        this.authz = authz;
        this.audit = audit;
        this.clock = clock;
        this.labels = labels;
    }

    // ------------------------------------------------------------------------------------------------ requests

    @AttTransactional
    public TripRow request(UUID employmentId, TripInput in) {
        String kind = kind(in.kind());
        if (in.startDate() == null) {
            throw invalid("start-date-required", "The start date is required");
        }
        LocalDate end = in.endDate() == null ? in.startDate() : in.endDate();
        if (end.isBefore(in.startDate())) {
            throw invalid("invalid-range", "The end date is on or after the start date");
        }
        if (ChronoUnit.DAYS.between(in.startDate(), end) >= MAX_RANGE_DAYS) {
            throw invalid("range-too-long", "A request covers at most " + MAX_RANGE_DAYS + " days");
        }
        String startPart = part(in.startPart());
        String endPart = part(in.endPart());
        if (in.startDate().equals(end) && "PM".equals(startPart) && "AM".equals(endPart)) {
            throw invalid("invalid-part", "A one-day request cannot start in the afternoon and end at noon");
        }
        var where = require(AttendancePermissions.TRIP_REQUEST, employmentId, in.startDate());
        var facts = leave.employment(employmentId, in.startDate())
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        if (!facts.employedOn(in.startDate()) || !facts.employedOn(end)) {
            throw invalid("outside-employment", "The request lies within the employment");
        }
        String destination = text(in.destination());
        boolean overseas = Boolean.TRUE.equals(in.overseas());
        String country = text(in.countryCode()) == null ? null : in.countryCode().strip().toUpperCase(Locale.ROOT);
        if (TripStore.TRIP.equals(kind)) {
            if (destination == null) {
                throw invalid("destination-required", "A business trip needs a destination");
            }
            if (overseas && (country == null || !country.matches("^[A-Z]{2}$") || "VN".equals(country))) {
                throw invalid("country-required", "An overseas trip needs the ISO country code (not VN)");
            }
        }
        if (!leave.frozenPeriods(where.legalEntityId(), in.startDate(), end).isEmpty()) {
            throw ApiException.conflict("period-frozen", "An attendance period of these days is closed or locked; "
                    + "reopen it first");
        }
        if (store.tripOverlaps(employmentId, in.startDate(), end, startPart, endPart, null)) {
            throw ApiException.conflict("trip-overlap", "Another pending or approved trip / WFH covers these days");
        }
        if (store.leaveOverlaps(employmentId, in.startDate(), end, startPart, endPart)) {
            throw ApiException.conflict("leave-overlap", "A pending or approved leave covers these days");
        }
        BigDecimal days = LeaveRules.total(LeaveRules.countedDays(plans.plan(employmentId, in.startDate(), end),
                "WORKING_DAY", startPart, endPart));
        if (days.signum() == 0) {
            throw invalid("no-working-days", "The range has no working day in the schedule");
        }
        UUID id = store.insert(new NewTrip(kind, employmentId, facts.personId(), where.legalEntityId(),
                where.orgUnitId(), in.startDate(), end, startPart, endPart, days, destination,
                TripStore.TRIP.equals(kind) && overseas, TripStore.TRIP.equals(kind) && overseas ? country : null,
                text(in.purpose()), in.costCentreId(), text(in.projectCode()), text(in.reason())));
        Map<String, Object> summary = new LinkedHashMap<>();
        var who = labels.subject(employmentId);
        if (who != null && who.employeeNo() != null) {
            summary.put("employeeNo", who.employeeNo());
        }
        if (who != null && who.fullName() != null) {
            summary.put("employeeName", who.fullName());
        }
        summary.put("startDate", in.startDate().toString());
        summary.put("endDate", end.toString());
        summary.put("startPart", startPart);
        summary.put("endPart", endPart);
        summary.put("durationDays", days);
        boolean trip = TripStore.TRIP.equals(kind);
        if (trip) {
            summary.put("destination", destination);
            summary.put("overseas", overseas);
            if (overseas) {
                summary.put("countryCode", country);
            }
            if (text(in.purpose()) != null) {
                summary.put("purpose", text(in.purpose()));
            }
            if (text(in.projectCode()) != null) {
                summary.put("projectCode", text(in.projectCode()));
            }
        } else if (text(in.reason()) != null) {
            summary.put("reason", text(in.reason()));
        }
        var started = workflow.start(new StartRequest(trip ? TripCatalogues.PROCESS_TRIP : TripCatalogues.PROCESS_WFH,
                trip ? TripCatalogues.SUBJECT_TRIP : TripCatalogues.SUBJECT_WFH, id, 0,
                (trip ? "att-trip-" : "att-wfh-") + id, null, facts.personId(), where.legalEntityId(),
                where.orgUnitId(), where.locationId(), null, summary,
                trip ? Map.of("overseas", overseas, "durationDays", days) : Map.of("durationDays", days), Map.of()));
        store.setWorkflow(kind, id, started.instanceId());
        if ("APPROVED".equals(started.status())) {
            applyOutcome(id, "APPROVED", null);
        }
        return store.find(id).orElseThrow();
    }

    /** Applies the final workflow outcome; idempotent, and a no-op once the request left PENDING. */
    @AttTransactional
    public Map<String, Object> applyOutcome(UUID id, String outcome, UUID decidedBy) {
        TripRow r = store.findForUpdate(id).orElseThrow(() -> ApiException.notFound("Trip / WFH request", id));
        if (!"PENDING".equals(r.status())) {
            return Map.of("status", r.status());
        }
        String to = switch (outcome) {
            case "APPROVED" -> "APPROVED";
            case "REJECTED" -> "REJECTED";
            default -> "CANCELLED";
        };
        store.setStatus(r.kind(), r.id(), "PENDING", to, decidedBy, null);
        if ("APPROVED".equals(to)) {
            TripRow after = store.find(id).orElseThrow();
            changed(after, "APPROVED", after.startDate(), after.endDate());
        }
        return Map.of("status", to);
    }

    /** Withdraws a PENDING request (its employee or a manager in scope); the Core workflow is cancelled. */
    @AttTransactional
    public TripRow withdraw(UUID id, String reason) {
        TripRow r = store.findForUpdate(id).orElseThrow(() -> ApiException.notFound("Trip / WFH request", id));
        require(AttendancePermissions.TRIP_REQUEST, r.employmentId(), r.startDate());
        if (!"PENDING".equals(r.status())) {
            throw ApiException.conflict("not-pending", "Only a pending request is withdrawn (it is " + r.status()
                    + "); an approved one is cancelled with a reason");
        }
        store.setStatus(r.kind(), r.id(), "PENDING", "CANCELLED", null, text(reason));
        if (r.workflowInstanceId() != null) {
            workflow.cancelByOwner(r.workflowInstanceId(), text(reason) == null ? "Withdrawn" : text(reason));
        }
        return store.find(id).orElseThrow();
    }

    /**
     * Cancels an APPROVED request with a reason: HR ({@code att.trip.manage}) at any time, the employee before the
     * start. The released days are recomputed; a LOCKED period gets a retro delta, a CLOSED one is refused.
     */
    @AttTransactional
    public TripRow cancel(UUID id, String reason) {
        TripRow r = store.findForUpdate(id).orElseThrow(() -> ApiException.notFound("Trip / WFH request", id));
        String why = text(reason);
        if (why == null) {
            throw invalid("reason-required", "A reason is required");
        }
        if (!"APPROVED".equals(r.status())) {
            throw ApiException.conflict("not-approved", "Only an approved request is cancelled (it is " + r.status()
                    + "); a pending one is withdrawn");
        }
        AuthorizationTarget t = target(r.employmentId(), r.startDate());
        String role;
        if (authz.can(AttendancePermissions.TRIP_MANAGE, t, r.startDate())) {
            role = "HR";
        } else if (authz.can(AttendancePermissions.TRIP_REQUEST, t, r.startDate())) {
            if (!clock.today().isBefore(r.startDate())) {
                throw ApiException.conflict("request-started", "The request has started: ask HR to cancel it");
            }
            role = "EMPLOYEE";
        } else {
            throw notInScope(r.employmentId());
        }
        List<String> frozen = leave.frozenPeriods(r.legalEntityId(), r.startDate(), r.endDate());
        if (frozen.contains("CLOSED")) {
            throw ApiException.conflict("period-closed", "An attendance period of these days is closed; reopen it "
                    + "first (a locked period gets a retro delta instead)");
        }
        store.setStatus(r.kind(), r.id(), "APPROVED", "CANCELLED", null, why);
        TripRow after = store.find(id).orElseThrow();
        audit.record(new BusinessAction("CANCEL", "att", TripStore.WFH.equals(r.kind()) ? "remote_work_request"
                : "business_trip", r.id(), r.legalEntityId(), Map.of("reason", why, "actorRole", role)));
        changed(after, "CANCELLED", r.startDate(), r.endDate());
        return after;
    }

    // ------------------------------------------------------------------------------------------------- reads

    @AttTransactional(readOnly = true)
    public TripRow get(UUID id) {
        TripRow r = store.find(id).orElseThrow(() -> ApiException.notFound("Trip / WFH request", id));
        require(AttendancePermissions.TRIP_VIEW, r.employmentId(), r.startDate());
        return r;
    }

    @AttTransactional(readOnly = true)
    public List<TripRow> ofEmployment(UUID employmentId, LocalDate from, LocalDate to) {
        range(from, to);
        require(AttendancePermissions.TRIP_VIEW, employmentId, to);
        return store.ofEmployment(employmentId, from, to);
    }

    @AttTransactional(readOnly = true)
    public List<TripRow> list(String kind, String status, UUID legalEntityId, UUID orgUnitId, LocalDate from,
            LocalDate to, int limit, int offset) {
        range(from, to);
        return store.list(kind == null ? null : kind(kind), status == null ? null : status.strip()
                .toUpperCase(Locale.ROOT), legalEntityId, orgUnitId, from, to,
                authz.scopeFor(AttendancePermissions.TRIP_VIEW, clock.today()), Math.clamp(limit, 1, 2000),
                Math.max(0, offset));
    }

    // ------------------------------------------------------------------------------------------------ helpers

    /** Day recomputation of {@code [from, to]} after commit, and the trip event for People. */
    private void changed(TripRow r, String status, LocalDate from, LocalDate to) {
        boolean retro = !leave.frozenPeriods(r.legalEntityId(), from, to).isEmpty();
        events.publishEvent(new EmploymentDaysChanged(TenantContext.current().tenantId(), r.employmentId(), from, to,
                TripStore.WFH.equals(r.kind()) ? "WFH" : "TRIP"));
        if (TripStore.TRIP.equals(r.kind())) {
            outbox.publish(new BusinessTripApproved(TenantContext.current().tenantId(), r.legalEntityId(), r.id(),
                    r.employmentId(), r.personId(), r.startDate(), r.endDate(), r.startPart(), r.endPart(),
                    r.durationDays(), r.destination(), r.overseas(), r.countryCode(), r.costCentreId(),
                    r.projectCode(), status, retro));
        }
    }

    private static String kind(String k) {
        String v = k == null ? null : k.strip().toUpperCase(Locale.ROOT);
        if (!TripStore.TRIP.equals(v) && !TripStore.WFH.equals(v)) {
            throw invalid("invalid-kind", "The kind is TRIP or WFH");
        }
        return v;
    }

    private static String part(String p) {
        String v = p == null || p.isBlank() ? "FULL" : p.strip().toUpperCase(Locale.ROOT);
        if (!LeaveRules.PARTS.contains(v)) {
            throw invalid("invalid-part", "Parts are FULL, AM or PM");
        }
        return v;
    }

    private static String text(String s) {
        return s == null || s.isBlank() ? null : s.strip();
    }

    private PunchStore.Placement require(String permission, UUID employmentId, LocalDate date) {
        PunchStore.Placement p = punches.placement(employmentId, date)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        if (!authz.can(permission, new AuthorizationTarget.Employee(employmentId, p.legalEntityId(), p.orgUnitId(),
                p.locationId()), date)) {
            throw notInScope(employmentId);
        }
        return p;
    }

    private AuthorizationTarget target(UUID employmentId, LocalDate date) {
        PunchStore.Placement p = punches.placement(employmentId, date)
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        return new AuthorizationTarget.Employee(employmentId, p.legalEntityId(), p.orgUnitId(), p.locationId());
    }

    private static ApiException notInScope(UUID employmentId) {
        return new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                "Employment " + employmentId + " is outside your data scope");
    }

    private static void range(LocalDate from, LocalDate to) {
        if (from == null || to == null || to.isBefore(from)) {
            throw invalid("invalid-range", "Give from and to (to on or after from)");
        }
        if (Period.between(from, to).toTotalMonths() >= 24) {
            throw invalid("range-too-long", "The range is at most 2 years");
        }
    }

    private static ApiException invalid(String code, String message) {
        return ApiException.unprocessable(code, message);
    }
}
