package vn.yourhrm.attendance.internal.application.leave;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Map;
import java.util.Optional;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.SiContributionYearsSource;
import vn.yourhrm.attendance.internal.application.AttendanceLegalParameters;
import vn.yourhrm.attendance.internal.application.ess.AttendanceEssService;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules;
import vn.yourhrm.attendance.internal.domain.leave.LeaveRules.CountedDay;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.RequestRow;
import vn.yourhrm.attendance.internal.infra.leave.LeaveStore.TypeRow;
import vn.yourhrm.attendance.internal.infra.punch.PunchStore;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.legal.LegalParameters.Scope;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * SI sick days used in a calendar year against the SI entitlement (BR-ATT-064, Luật BHXH 2024 Art. 43 [verify-legal]):
 * information and a warning, never a block. Days used = approved requests of the SICK category (working days of the
 * request in the year), pending ones shown apart. The entitlement comes from the legal parameter
 * {@value #PARAM} by years of BHXH contribution (Payroll, {@link SiContributionYearsSource}) and the hazardous-job
 * flag ({@code att.protected_flags}), e.g. {@code {"normal":[{"minYears":0,"days":30},{"minYears":15,"days":40},
 * {"minYears":30,"days":60}],"hazardous":[{"minYears":0,"days":40},{"minYears":15,"days":50},{"minYears":30,
 * "days":70}]}}. Without the parameter or the years the entitlement is unknown (status UNKNOWN). Long-term illness
 * (180 days, BR-ATT-063 flag) is not tracked here.
 */
@Service
public class SiSickLeaveTracker {

    /** LPS key (T&amp;A proposal, [verify-legal]): SI sick-leave days per year by years of contribution. */
    public static final String PARAM = "LEAVE.SI_SICK.ENTITLEMENT_DAYS";
    static final String CATEGORY = "SICK";
    /** Share of the entitlement from which the status is NEAR. */
    static final BigDecimal NEAR_SHARE = new BigDecimal("0.8");

    /** One request counted in the year. */
    public record UsedRequest(UUID requestId, String leaveTypeCode, LocalDate startDate, LocalDate endDate,
            String status, BigDecimal daysInYear) {
    }

    /**
     * @param status OK, NEAR (≥ 80 %), EXCEEDED (used + pending above the entitlement) or UNKNOWN (no entitlement)
     */
    public record Usage(UUID employmentId, int year, BigDecimal usedDays, BigDecimal pendingDays,
            BigDecimal entitlementDays, BigDecimal siYears, boolean hazardous, BigDecimal remainingDays, String status,
            List<UsedRequest> requests) {
    }

    private final LeaveStore store;
    private final LeaveEntitlements entitlements;
    private final PunchStore punches;
    private final AttendanceLegalParameters legal;
    private final ObjectProvider<SiContributionYearsSource> years;
    private final AuthorizationService authz;
    private final BusinessClock clock;
    private final ObjectProvider<AttendanceEssService> me;

    public SiSickLeaveTracker(LeaveStore store, LeaveEntitlements entitlements, PunchStore punches,
            AttendanceLegalParameters legal, ObjectProvider<SiContributionYearsSource> years,
            AuthorizationService authz, BusinessClock clock, ObjectProvider<AttendanceEssService> me) {
        this.me = me;
        this.store = store;
        this.entitlements = entitlements;
        this.punches = punches;
        this.legal = legal;
        this.years = years;
        this.authz = authz;
        this.clock = clock;
    }

    /** The usage of an employment in a calendar year, in the caller's scope of {@code att.leave_balance.view}. */
    @AttTransactional(readOnly = true)
    public Usage usage(UUID employmentId, int year) {
        LocalDate asOf = asOf(year);
        var p = punches.placement(employmentId, asOf).or(() -> punches.placement(employmentId, clock.today()))
                .orElseThrow(() -> ApiException.notFound("Employment", employmentId));
        if (!authz.can(AttendancePermissions.LEAVE_BALANCE_VIEW, new AuthorizationTarget.Employee(employmentId,
                p.legalEntityId(), p.orgUnitId(), p.locationId()), asOf)) {
            throw new ApiException(HttpStatus.FORBIDDEN, "employment-not-in-scope",
                    "Employment " + employmentId + " is outside your data scope");
        }
        return compute(employmentId, year, null, BigDecimal.ZERO);
    }

    /** The caller's own usage (ESS): the employment comes from the SELF scope of {@code att.ess.view}. */
    @AttTransactional(readOnly = true)
    public Usage myUsage(UUID requestedEmployment, int year) {
        return compute(me.getObject().employment(requestedEmployment), year, null, BigDecimal.ZERO);
    }

    /**
     * Warnings for a new SICK request (preview / submit): {@code si-sick-entitlement-exceeded <year>} when the days
     * already used or pending plus the new ones pass the entitlement, {@code si-sick-entitlement-near <year>} from
     * 80 %. Never blocks (BR-ATT-064).
     */
    public List<String> warnings(UUID employmentId, String category, Map<Integer, BigDecimal> newDaysPerYear,
            UUID exceptRequestId) {
        if (!CATEGORY.equals(category)) {
            return List.of();
        }
        List<String> out = new ArrayList<>();
        for (var e : newDaysPerYear.entrySet()) {
            Usage u = compute(employmentId, e.getKey(), exceptRequestId, e.getValue());
            if ("EXCEEDED".equals(u.status())) {
                out.add("si-sick-entitlement-exceeded " + e.getKey());
            } else if ("NEAR".equals(u.status())) {
                out.add("si-sick-entitlement-near " + e.getKey());
            }
        }
        return out;
    }

    // ------------------------------------------------------------------------------------------------ engine

    private LocalDate asOf(int year) {
        LocalDate end = LocalDate.of(year, 12, 31);
        LocalDate today = clock.today();
        return today.isBefore(end) && today.getYear() == year ? today : end;
    }

    private Usage compute(UUID employmentId, int year, UUID exceptRequestId, BigDecimal extra) {
        LocalDate from = LocalDate.of(year, 1, 1);
        LocalDate to = LocalDate.of(year, 12, 31);
        Map<UUID, TypeRow> types = new java.util.HashMap<>();
        store.types().forEach(t -> types.put(t.id(), t));
        BigDecimal used = BigDecimal.ZERO;
        BigDecimal pending = extra;
        List<UsedRequest> list = new ArrayList<>();
        for (RequestRow r : store.requestsOf(employmentId, from, to, LeaveRequestService.OPEN)) {
            TypeRow t = types.get(r.leaveTypeId());
            if (t == null || !CATEGORY.equals(t.data().category()) || r.id().equals(exceptRequestId)) {
                continue;
            }
            BigDecimal days = daysInYear(r, t, from, to);
            if (days.signum() == 0) {
                continue;
            }
            if ("APPROVED".equals(r.status())) {
                used = used.add(days);
            } else {
                pending = pending.add(days);
            }
            list.add(new UsedRequest(r.id(), r.leaveTypeCode(), r.startDate(), r.effectiveEnd(), r.status(), days));
        }
        list.sort(Comparator.comparing(UsedRequest::startDate));
        LocalDate asOf = asOf(year);
        UUID personId = punches.personOf(employmentId).orElse(null);
        Optional<BigDecimal> siYears = Optional.empty();
        SiContributionYearsSource src = years.getIfAvailable();
        if (src != null && personId != null) {
            try {
                siYears = src.siYears(personId, asOf);
            } catch (RuntimeException ex) {
                siYears = Optional.empty();
            }
        }
        boolean hazardous = store.jobFlags(employmentId, asOf).hazardous();
        UUID le = punches.placement(employmentId, asOf).map(PunchStore.Placement::legalEntityId).orElse(null);
        BigDecimal entitlement = siYears.flatMap(y -> entitlement(le, asOf, y, hazardous)).orElse(null);
        String status;
        BigDecimal remaining = null;
        BigDecimal total = used.add(pending);
        if (entitlement == null) {
            status = "UNKNOWN";
        } else {
            remaining = entitlement.subtract(used);
            status = total.compareTo(entitlement) > 0 ? "EXCEEDED"
                    : total.compareTo(entitlement.multiply(NEAR_SHARE)) >= 0 ? "NEAR" : "OK";
        }
        return new Usage(employmentId, year, used, pending.subtract(extra), entitlement, siYears.orElse(null),
                hazardous, remaining, status, list);
    }

    private BigDecimal daysInYear(RequestRow r, TypeRow t, LocalDate from, LocalDate to) {
        LocalDate end = r.effectiveEnd();
        if (!r.startDate().isBefore(from) && !end.isAfter(to)) {
            return r.durationDays();
        }
        if ("HOUR".equals(r.requestUnit())) {
            return r.startDate().getYear() == from.getYear() ? r.durationDays() : BigDecimal.ZERO;
        }
        LocalDate s = r.startDate().isBefore(from) ? from : r.startDate();
        LocalDate e = end.isAfter(to) ? to : end;
        if (e.isBefore(s)) {
            return BigDecimal.ZERO;
        }
        List<LeaveRules.PlanDay> plan = "CALENDAR_DAY".equals(t.data().countingBasis())
                ? s.datesUntil(e.plusDays(1)).map(d -> new LeaveRules.PlanDay(d, true, BigDecimal.ONE)).toList()
                : entitlements.plan(r.employmentId(), s, e);
        List<CountedDay> days = LeaveRules.countedDays(plan, t.data().countingBasis(),
                s.equals(r.startDate()) ? r.startPart() : "FULL", e.equals(end) ? r.endPart() : "FULL");
        return LeaveRules.total(days);
    }

    /** The entitlement of the tier reached by {@code siYears} (highest {@code minYears} ≤ years). */
    @SuppressWarnings("unchecked")
    private Optional<BigDecimal> entitlement(UUID le, LocalDate asOf, BigDecimal siYears, boolean hazardous) {
        Map<String, Object> m;
        try {
            m = legal.find(PARAM, new Scope(le, null), asOf).map(v -> v.asMap()).orElse(null);
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
        if (m == null) {
            return Optional.empty();
        }
        Object tiers = m.get(hazardous && m.containsKey("hazardous") ? "hazardous" : "normal");
        if (!(tiers instanceof List<?> list)) {
            return Optional.empty();
        }
        BigDecimal best = null;
        BigDecimal bestMin = null;
        for (Object o : list) {
            if (!(o instanceof Map<?, ?> tier)) {
                continue;
            }
            BigDecimal min = new BigDecimal(String.valueOf(((Map<String, Object>) tier).getOrDefault("minYears", 0)));
            Object days = tier.get("days");
            if (days == null || min.compareTo(siYears) > 0) {
                continue;
            }
            if (bestMin == null || min.compareTo(bestMin) > 0) {
                bestMin = min;
                best = new BigDecimal(days.toString());
            }
        }
        return Optional.ofNullable(best);
    }
}
