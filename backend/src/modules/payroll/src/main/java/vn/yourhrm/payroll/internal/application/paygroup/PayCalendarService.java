package vn.yourhrm.payroll.internal.application.paygroup;

import java.math.BigDecimal;
import java.time.Instant;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.payroll.api.PayCalendarPublished;
import vn.yourhrm.payroll.api.PayrollPermissions;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.PlannedPeriod;
import vn.yourhrm.payroll.internal.domain.paygroup.PayCalendarPlanner.WorkingDays;
import vn.yourhrm.payroll.internal.domain.paygroup.PayGroupSpec;
import vn.yourhrm.payroll.internal.infra.PayOutbox;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.CalendarRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.GroupRow;
import vn.yourhrm.payroll.internal.infra.paygroup.PayGroupStore.PeriodRow;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * The pay calendar of a pay group (BR-PAY-008, US-PAY-019; IF-PAY-P-05) and the publication of its standard-day method
 * (BR-PAY-009, US-PAY-020).
 *
 * <ul>
 * <li>{@link #generate}: the 12 periods of a year as a DRAFT calendar (boundaries, attendance / OT cut-offs, T&amp;A
 * close and approval deadlines, pay date, standard-day method). A DRAFT is regenerated freely.</li>
 * <li>{@link #publish}: DRAFT → PUBLISHED and {@code pay.PayCalendarPublished}, from which T&amp;A opens its attendance
 * periods and computes {@code STD_DAYS} / {@code STD_HOURS}; T&amp;A's close-deadline reminders run on the published
 * deadline.</li>
 * <li>A group setting change ({@link #applyGroupChange}) or a method change ({@link #applyMethodChange}) recomputes the
 * periods still OPEN and not used by a payroll run and republishes. Periods of a PUBLISHED calendar are never deleted
 * and their boundaries never move (the group's structure is locked once published).</li>
 * </ul>
 * Data scope: the legal entity of the group ({@code pay.paygroup.view} to read, {@code pay.calendar.publish} to
 * generate and publish).
 */
@Service
public class PayCalendarService {

    /** One period as shown, with the warnings of its dates and whether a payroll run uses it. */
    public record PeriodView(UUID id, LocalDate periodMonth, LocalDate periodStart, LocalDate periodEnd,
            LocalDate attendanceCutoffDate, LocalDate otPeriodStart, LocalDate otPeriodEnd,
            LocalDate attCloseDeadline, LocalDate approvalDeadline, LocalDate payDate, String stdDayMethod,
            BigDecimal stdDayValue, String status, boolean usedByRun, List<String> warnings) {
    }

    /**
     * @param warnings calendar-level warnings: {@value #NO_HOLIDAY_CALENDAR} when the legal entity has no T&amp;A holiday
     *                 calendar for part of the year, so its deadlines count Monday to Friday only (decision P7-01)
     */
    public record CalendarView(UUID id, UUID payGroupId, int calendarYear, String status, Instant publishedAt,
            int version, List<PeriodView> periods, List<String> warnings) {
    }

    public static final String NO_HOLIDAY_CALENDAR = "no-holiday-calendar";

    static final int MIN_YEAR = 2000;
    static final int MAX_YEAR = 2100;

    private final PayGroupStore store;
    private final PayOutbox outbox;
    private final LegalEntityWorkingDays workingDays;
    private final AuthorizationService authz;

    public PayCalendarService(PayGroupStore store, PayOutbox outbox, LegalEntityWorkingDays workingDays,
            AuthorizationService authz) {
        this.store = store;
        this.outbox = outbox;
        this.workingDays = workingDays;
        this.authz = authz;
    }

    @PayTransactional(readOnly = true)
    public List<CalendarView> calendars(UUID payGroupId) {
        GroupRow g = readable(payGroupId);
        return store.calendars(payGroupId).stream().map(c -> view(g, c)).toList();
    }

    @PayTransactional(readOnly = true)
    public CalendarView calendar(UUID payGroupId, int year) {
        GroupRow g = readable(payGroupId);
        return view(g, store.calendar(payGroupId, year)
                .orElseThrow(() -> ApiException.notFound("pay calendar", payGroupId + "/" + year)));
    }

    /** Creates or regenerates the DRAFT calendar of {@code year}. */
    @PayTransactional
    public CalendarView generate(UUID payGroupId, int year) {
        checkYear(year);
        GroupRow g = writable(payGroupId);
        if (!"ACTIVE".equals(g.status())) {
            throw ApiException.conflict("pay-group-inactive", "An inactive pay group gets no new calendar");
        }
        CalendarRow c = store.calendar(payGroupId, year).orElse(null);
        UUID calendarId;
        if (c == null) {
            calendarId = store.insertCalendar(payGroupId, year);
        } else if ("DRAFT".equals(c.status())) {
            store.deleteDraftPeriods(c.id());
            store.touchCalendar(c.id());
            calendarId = c.id();
        } else {
            throw ApiException.conflict("pay-calendar-published", "The " + year + " calendar is already published;"
                    + " change the pay group's settings to republish its open periods");
        }
        for (PlannedPeriod p : PayCalendarPlanner.year(g.spec(), year, workingDays.forYear(g.spec()
                .legalEntityId(), year))) {
            store.insertPeriod(payGroupId, calendarId, p);
        }
        return view(g, store.calendar(payGroupId, year).orElseThrow());
    }

    /** DRAFT → PUBLISHED; emits {@code pay.PayCalendarPublished}. */
    @PayTransactional
    public CalendarView publish(UUID payGroupId, int year) {
        GroupRow g = writable(payGroupId);
        CalendarRow c = store.calendar(payGroupId, year)
                .orElseThrow(() -> ApiException.notFound("pay calendar", payGroupId + "/" + year));
        if (!"DRAFT".equals(c.status())) {
            throw ApiException.conflict("pay-calendar-published", "The " + year + " calendar is already published");
        }
        if (store.periods(c.id()).isEmpty()) {
            throw ApiException.conflict("pay-calendar-empty", "Generate the periods before publishing");
        }
        store.markPublished(c.id());
        emit(g, store.calendar(payGroupId, year).orElseThrow());
        return view(g, store.calendar(payGroupId, year).orElseThrow());
    }

    /**
     * After a change of the group's settings (other than its structure and method, already checked by the caller):
     * DRAFT calendars are regenerated; in PUBLISHED calendars the periods still OPEN and not used by a run get the new
     * cut-offs, deadlines and pay date, keep their own method, and the calendar is republished.
     *
     * @return the calendar years republished
     */
    List<Integer> applyGroupChange(GroupRow g) {
        List<Integer> republished = new ArrayList<>();
        for (CalendarRow c : store.calendars(g.id())) {
            if ("DRAFT".equals(c.status())) {
                store.deleteDraftPeriods(c.id());
                for (PlannedPeriod p : PayCalendarPlanner.year(g.spec(), c.calendarYear(),
                        workingDays.forYear(g.spec().legalEntityId(), c.calendarYear()))) {
                    store.insertPeriod(g.id(), c.id(), p);
                }
                store.touchCalendar(c.id());
                continue;
            }
            if (!"PUBLISHED".equals(c.status())) {
                continue;
            }
            List<PeriodRow> rows = store.periods(c.id());
            Set<UUID> used = store.periodsUsedByRuns(rows.stream().map(PeriodRow::id).toList());
            WorkingDays wd = workingDays.forYear(g.spec().legalEntityId(), c.calendarYear());
            boolean changed = false;
            for (PeriodRow r : rows) {
                if (!"OPEN".equals(r.status()) || used.contains(r.id())) {
                    continue;
                }
                PlannedPeriod p = PayCalendarPlanner.withMethod(
                        PayCalendarPlanner.period(g.spec(), YearMonth.from(r.periodMonth()), wd), r.stdDayMethod(),
                        r.stdDayValue());
                if (differs(r, p)) {
                    store.updatePeriod(r.id(), p);
                    changed = true;
                }
            }
            if (changed) {
                store.markPublished(c.id());
                emit(g, store.calendar(g.id(), c.calendarYear()).orElseThrow());
                republished.add(c.calendarYear());
            }
        }
        return republished;
    }

    /**
     * The group's (already stored) method applies to every period starting on or after {@code effectiveFrom}
     * (US-PAY-020); each of them must still be OPEN and unused by a payroll run (409
     * {@code std-day-method-period-in-use} otherwise). Earlier periods keep their method.
     *
     * @return the ids of the periods changed
     */
    List<UUID> applyMethodChange(GroupRow g, LocalDate effectiveFrom) {
        List<PeriodRow> affected = store.groupPeriods(g.id()).stream()
                .filter(r -> !r.periodStart().isBefore(effectiveFrom)).toList();
        Set<UUID> used = store.periodsUsedByRuns(affected.stream().map(PeriodRow::id).toList());
        List<String> blocked = affected.stream().filter(r -> !"OPEN".equals(r.status()) || used.contains(r.id()))
                .map(r -> r.periodMonth().toString()).toList();
        if (!blocked.isEmpty()) {
            throw new ApiException(HttpStatus.CONFLICT, "std-day-method-period-in-use",
                    "The method can only change from a period that is open and not used by a payroll run; in use: "
                            + String.join(", ", blocked),
                    Map.of("periods", blocked));
        }
        List<UUID> changed = new ArrayList<>();
        Map<UUID, List<PeriodRow>> byCalendar = affected.stream()
                .filter(r -> r.calendarId() != null)
                .filter(r -> r.stdDayMethod() != g.spec().stdDayMethod()
                        || !sameValue(r.stdDayValue(), g.spec().stdDayValue()))
                .collect(Collectors.groupingBy(PeriodRow::calendarId));
        for (CalendarRow c : store.calendars(g.id())) {
            List<PeriodRow> rows = byCalendar.get(c.id());
            if (rows == null) {
                continue;
            }
            for (PeriodRow r : rows) {
                PlannedPeriod current = new PlannedPeriod(r.periodMonth(), r.periodStart(), r.periodEnd(),
                        r.attendanceCutoffDate(), otStart(g.spec(), r, null), otEnd(r), r.attCloseDeadline(),
                        r.approvalDeadline(), r.payDate(), g.spec().stdDayMethod(), g.spec().stdDayValue(),
                        List.of());
                store.updatePeriod(r.id(), current);
                changed.add(r.id());
            }
            if ("PUBLISHED".equals(c.status())) {
                store.markPublished(c.id());
                emit(g, store.calendar(g.id(), c.calendarYear()).orElseThrow());
            } else {
                store.touchCalendar(c.id());
            }
        }
        return changed;
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void emit(GroupRow g, CalendarRow c) {
        List<PeriodRow> all = store.groupPeriods(g.id());
        List<PayCalendarPublished.Period> periods = new ArrayList<>();
        for (PeriodRow r : all) {
            if (!c.id().equals(r.calendarId())) {
                continue;
            }
            periods.add(new PayCalendarPublished.Period(r.id(), r.periodMonth(), r.periodStart(), r.periodEnd(),
                    r.attendanceCutoffDate(), otStart(g.spec(), r, all), otEnd(r), r.attCloseDeadline(),
                    r.approvalDeadline(), r.payDate(), r.stdDayMethod().name(), r.stdDayValue(), r.status()));
        }
        outbox.publish(new PayCalendarPublished(TenantContext.current().tenantId(), g.spec().legalEntityId(), g.id(),
                g.spec().code(), c.id(), c.calendarYear(), periods));
    }

    /**
     * Start of the OT period: the day after the previous period's OT cut-off; for the first period of the group, the
     * day after the OT cut-off day of the previous month. Without an OT cut-off, the period start.
     */
    private static LocalDate otStart(PayGroupSpec spec, PeriodRow r, List<PeriodRow> groupPeriods) {
        if (r.otCutoffDate() == null) {
            return r.periodStart();
        }
        if (groupPeriods != null) {
            PeriodRow previous = null;
            for (PeriodRow p : groupPeriods) {
                if (p.periodStart().isBefore(r.periodStart())) {
                    previous = p;
                }
            }
            if (previous != null && previous.otCutoffDate() != null
                    && previous.periodEnd().plusDays(1).equals(r.periodStart())) {
                return previous.otCutoffDate().plusDays(1);
            }
        }
        int day = spec.otCutoffDay() != null ? spec.otCutoffDay() : r.otCutoffDate().getDayOfMonth();
        return PayCalendarPlanner.cutoff(day, r.periodStart().minusDays(1)).plusDays(1);
    }

    private static LocalDate otEnd(PeriodRow r) {
        return r.otCutoffDate() == null ? r.periodEnd() : r.otCutoffDate();
    }

    private static boolean differs(PeriodRow r, PlannedPeriod p) {
        LocalDate otCut = p.otPeriodEnd().equals(p.periodEnd()) && p.otPeriodStart().equals(p.periodStart()) ? null
                : p.otPeriodEnd();
        return !p.attendanceCutoffDate().equals(r.attendanceCutoffDate())
                || !java.util.Objects.equals(otCut, r.otCutoffDate())
                || !p.attCloseDeadline().equals(r.attCloseDeadline())
                || !p.approvalDeadline().equals(r.approvalDeadline()) || !p.payDate().equals(r.payDate());
    }

    private static boolean sameValue(BigDecimal a, BigDecimal b) {
        return a == null ? b == null : b != null && a.compareTo(b) == 0;
    }

    private CalendarView view(GroupRow g, CalendarRow c) {
        List<PeriodRow> all = store.groupPeriods(g.id());
        List<PeriodRow> rows = all.stream().filter(r -> c.id().equals(r.calendarId())).toList();
        Set<UUID> used = store.periodsUsedByRuns(rows.stream().map(PeriodRow::id).toList());
        WorkingDays wd = workingDays.forYear(g.spec().legalEntityId(), c.calendarYear());
        List<PeriodView> periods = rows.stream().map(r -> {
            List<String> warnings = new ArrayList<>(2);
            if (r.payDate().isBefore(r.approvalDeadline())) {
                warnings.add(PayCalendarPlanner.PAY_DATE_BEFORE_APPROVAL);
            }
            if (!wd.isWorkingDay(r.payDate())) {
                warnings.add(PayCalendarPlanner.PAY_DATE_NOT_WORKING_DAY);
            }
            return new PeriodView(r.id(), r.periodMonth(), r.periodStart(), r.periodEnd(), r.attendanceCutoffDate(),
                    otStart(g.spec(), r, all), otEnd(r), r.attCloseDeadline(), r.approvalDeadline(), r.payDate(),
                    r.stdDayMethod().name(), r.stdDayValue(), r.status(), used.contains(r.id()), warnings);
        }).toList();
        List<String> warnings = workingDays.hasHolidayCalendar(g.spec().legalEntityId(), c.calendarYear()) ? List.of()
                : List.of(NO_HOLIDAY_CALENDAR);
        return new CalendarView(c.id(), c.payGroupId(), c.calendarYear(), c.status(), c.publishedAt(), c.version(),
                periods, warnings);
    }

    private GroupRow readable(UUID payGroupId) {
        GroupRow g = store.group(payGroupId).orElseThrow(() -> ApiException.notFound("pay group", payGroupId));
        if (!authz.can(PayrollPermissions.PAYGROUP_VIEW, new AuthorizationTarget.LegalEntity(g.spec()
                .legalEntityId()))) {
            throw ApiException.notFound("pay group", payGroupId);
        }
        return g;
    }

    private GroupRow writable(UUID payGroupId) {
        GroupRow g = store.lockGroup(payGroupId).orElseThrow(() -> ApiException.notFound("pay group", payGroupId));
        if (!authz.can(PayrollPermissions.CALENDAR_PUBLISH, new AuthorizationTarget.LegalEntity(g.spec()
                .legalEntityId()))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "out-of-scope",
                    "The pay group's legal entity is outside your data scope");
        }
        return g;
    }

    private static void checkYear(int year) {
        if (year < MIN_YEAR || year > MAX_YEAR) {
            throw ApiException.unprocessable("invalid-calendar-year", "The calendar year is " + MIN_YEAR + "-"
                    + MAX_YEAR);
        }
    }
}
