package vn.yourhrm.attendance.internal.application.schedule;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashSet;
import java.util.List;
import java.util.Locale;
import java.util.Optional;
import java.util.Set;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.schedule.PeopleStatusStore;
import vn.yourhrm.attendance.internal.infra.schedule.PeopleStatusStore.EmploymentPerson;
import vn.yourhrm.attendance.internal.infra.schedule.PeopleStatusStore.Suspension;
import vn.yourhrm.people.api.ContractEvents;
import vn.yourhrm.people.api.ContractEvents.ContractChanged;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.people.api.EmploymentEvents.EmployeeHired;
import vn.yourhrm.people.api.PersonEvents.PersonalDataChanged;
import vn.yourhrm.shared.common.tenancy.TenantContext;
import vn.yourhrm.shared.common.time.BusinessClock;

/**
 * The People facts of Q12 (decision-log §16) that change how days are processed without changing a schedule:
 * <ul>
 *   <li><b>Nationality</b> ({@code att.ext_hr_person}, ATT-005, Labour Code Art. 112(2)): from
 *       {@code people.EmployeeHired} v2 {@code nationalityCode}, and from {@code people.PersonalDataChanged} only when
 *       {@code changedFields} contains {@code nationality_code} (then null = cleared). A hire without a nationality
 *       (pre-v2 publisher) never clears a known one; when the person is unknown it is looked up in People's
 *       {@link EmployeeDirectory} ({@code PersonSummary.nationalityCode}). {@link #backfill} rebuilds it the same way.
 *       The holiday resolution of the employee's planned days ({@code WorkScheduleResolver}) uses it, so daily
 *       processing, leave durations and OT day types see the foreign-worker holidays;</li>
 *   <li><b>Contract suspensions</b> ({@code att.ext_hr_contract_suspension}, ATT-039): from
 *       {@code people.ContractChanged} v2 SUSPENDED / RESUMED with {@code [suspendedFrom, suspendedUntil]} (both
 *       inclusive; for RESUMED {@code effectiveDate} is the return date and {@code suspendedUntil} the recorded last
 *       day). A late SUSPENDED copy never reopens an ENDED suspension.</li>
 * </ul>
 * Every change publishes {@link EmploymentDaysChanged} for the affected days: daily processing recomputes them after
 * commit (CLOSED days stay frozen, LOCKED days become retro requests). Methods return whether something was applied
 * (inbox PROCESSED vs SKIPPED).
 */
@Component
public class PeopleStatusProjection {

    public static final String NATIONALITY_FIELD = "nationality_code";

    /** Outcome of {@link #backfill}. */
    public record BackfillSummary(int persons, int updated, int notVisible) {
    }

    private final PeopleStatusStore store;
    private final ObjectProvider<EmployeeDirectory> directory;
    private final ApplicationEventPublisher events;
    private final BusinessClock clock;

    PeopleStatusProjection(PeopleStatusStore store, ObjectProvider<EmployeeDirectory> directory,
            ApplicationEventPublisher events, BusinessClock clock) {
        this.store = store;
        this.directory = directory;
        this.events = events;
        this.clock = clock;
    }

    // ------------------------------------------------------------------------------------------------ nationality

    /** {@code people.EmployeeHired} v2: the person's nationality as published with the hire. */
    @AttTransactional
    public boolean hired(EmployeeHired e) {
        String code = normalise(e.nationalityCode());
        if (code == null) {
            if (store.nationality(e.personId()).isPresent()) {
                return false;                   // "not recorded" in the event never clears a known value
            }
            Optional<String> fromPeople = lookup(e.employmentId(), e.hireDate());
            if (fromPeople.isEmpty()) {
                return false;
            }
            code = fromPeople.get().isEmpty() ? null : fromPeople.get();
            apply(e.personId(), code, "DIRECTORY");
            return true;
        }
        apply(e.personId(), code, "HIRED");
        return true;
    }

    /** {@code people.PersonalDataChanged}: applies only when the nationality is one of the changed fields. */
    @AttTransactional
    public boolean personalDataChanged(PersonalDataChanged e) {
        if (!e.changedFields().contains(NATIONALITY_FIELD)) {
            return false;
        }
        apply(e.personId(), normalise(e.nationalityCode()), "PERSONAL_DATA");
        return true;
    }

    /**
     * Rebuilds {@code att.ext_hr_person} from People's {@link EmployeeDirectory} (go-live, repair): every person of a
     * known employment ({@code onlyMissing}: only persons without a row). Reads with the caller's
     * {@code hr.employee.view} scope; a person People does not show is counted as not visible and left as is.
     */
    @AttTransactional
    public BackfillSummary backfill(boolean onlyMissing) {
        Set<UUID> seen = new HashSet<>();
        int updated = 0;
        List<EmploymentPerson> rows = store.employmentsForBackfill(onlyMissing);
        for (EmploymentPerson r : rows) {
            if (seen.contains(r.personId())) {
                continue;
            }
            LocalDate asOf = r.terminationDate() != null && r.terminationDate().isBefore(clock.today())
                    ? r.terminationDate() : clock.today();
            if (asOf.isBefore(r.hireDate())) {
                asOf = r.hireDate();
            }
            Optional<String> code = lookup(r.employmentId(), asOf);
            if (code.isEmpty()) {
                continue;                       // another employment of the person may be visible
            }
            seen.add(r.personId());
            if (apply(r.personId(), code.get().isEmpty() ? null : code.get(), "DIRECTORY")) {
                updated++;
            }
        }
        Set<UUID> persons = new HashSet<>();
        rows.forEach(r -> persons.add(r.personId()));
        return new BackfillSummary(persons.size(), updated, persons.size() - seen.size());
    }

    private boolean apply(UUID personId, String code, String source) {
        boolean changed = store.upsertNationality(personId, code, source);
        if (changed) {
            // foreign-worker holidays of the past may appear or disappear: recompute (bounded by the triggers)
            for (EmploymentPerson emp : store.employmentsOfPerson(personId)) {
                publish(emp.employmentId(), emp.hireDate(), emp.terminationDate(), "NATIONALITY");
            }
        }
        return changed;
    }

    /** The nationality People shows for the employment's person; "" when recorded as none, empty when not visible. */
    private Optional<String> lookup(UUID employmentId, LocalDate asOf) {
        EmployeeDirectory dir = directory.getIfAvailable();
        if (dir == null || employmentId == null) {
            return Optional.empty();
        }
        try {
            return dir.snapshot(employmentId, asOf == null ? clock.today() : asOf, Instant.now())
                    .map(EmployeeDirectory.EmployeeSnapshot::person)
                    .map(p -> {
                        String n = normalise(p.nationalityCode());
                        return n == null ? "" : n;
                    });
        } catch (RuntimeException ex) {
            return Optional.empty();
        }
    }

    static String normalise(String code) {
        if (code == null || code.isBlank()) {
            return null;
        }
        String c = code.trim().toUpperCase(Locale.ROOT);
        return c.matches("[A-Z]{2}") ? c : null;
    }

    // ------------------------------------------------------------------------------------------------ suspension

    /** {@code people.ContractChanged} v2 SUSPENDED / RESUMED (other subtypes are not applied). */
    @AttTransactional
    public boolean contractChanged(ContractChanged e) {
        boolean suspended = ContractEvents.SUSPENDED.equals(e.subtype());
        boolean resumed = ContractEvents.RESUMED.equals(e.subtype());
        if ((!suspended && !resumed) || e.suspensionId() == null || e.employmentId() == null) {
            return false;
        }
        LocalDate from = e.suspendedFrom() != null ? e.suspendedFrom() : suspended ? e.effectiveDate() : null;
        Optional<Suspension> before = store.suspension(e.suspensionId());
        if (from == null) {
            from = before.map(Suspension::from).orElse(null);    // a v1 RESUMED: the start we already know
        }
        if (from == null) {
            throw new IllegalArgumentException("ContractChanged " + e.subtype() + " without the suspension start");
        }
        Suspension next;
        if (suspended) {
            if (before.isPresent() && "ENDED".equals(before.get().status())) {
                return false;                   // a late SUSPENDED never reopens an ended suspension
            }
            next = new Suspension(e.suspensionId(), e.employmentId(), from, e.suspendedUntil(), "ACTIVE", null);
        } else {
            LocalDate returnDate = e.effectiveDate();
            LocalDate until = e.suspendedUntil() != null ? e.suspendedUntil()
                    : returnDate != null ? returnDate.minusDays(1) : null;
            if (until != null && until.isBefore(from)) {
                until = from;
            }
            next = new Suspension(e.suspensionId(), e.employmentId(), from, until, "ENDED", returnDate);
        }
        store.upsertSuspension(next, e.personId(), e.suspensionReasonCode());
        // recompute the union of the old and the new range (a shortened suspension frees days, too)
        LocalDate rangeFrom = before.map(b -> b.from().isBefore(next.from()) ? b.from() : next.from())
                .orElse(next.from());
        LocalDate rangeTo = latest(next.until(), before.map(Suspension::until).orElse(null),
                before.isPresent() && before.get().until() == null);
        publish(e.employmentId(), rangeFrom, rangeTo, "SUSPENSION");
        return true;
    }

    /** The later of two inclusive ends; null (= up to today) when either is open. */
    private static LocalDate latest(LocalDate a, LocalDate b, boolean beforeOpen) {
        if (a == null || beforeOpen) {
            return null;
        }
        return b == null || a.isAfter(b) ? a : b;
    }

    private void publish(UUID employmentId, LocalDate from, LocalDate to, String cause) {
        events.publishEvent(new EmploymentDaysChanged(TenantContext.current().tenantId(), employmentId, from, to,
                cause));
    }
}
