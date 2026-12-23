package vn.yourhrm.attendance.internal.application.schedule;

import static vn.yourhrm.attendance.internal.application.schedule.ScheduleInputs.invalid;

import java.time.LocalDate;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.http.HttpStatus;
import org.springframework.stereotype.Service;
import vn.yourhrm.attendance.api.AttendancePermissions;
import vn.yourhrm.attendance.api.DaySwapChanged;
import vn.yourhrm.attendance.internal.infra.AttOutbox;
import vn.yourhrm.attendance.internal.infra.AttTransactional;
import vn.yourhrm.attendance.internal.infra.schedule.DaySwapStore;
import vn.yourhrm.attendance.internal.infra.schedule.DaySwapStore.SwapData;
import vn.yourhrm.attendance.internal.infra.schedule.DaySwapStore.SwapRow;
import vn.yourhrm.core.api.AuditLog;
import vn.yourhrm.core.api.AuditLog.BusinessAction;
import vn.yourhrm.shared.auth.api.AuthorizationService;
import vn.yourhrm.shared.auth.api.AuthorizationTarget;
import vn.yourhrm.shared.common.error.ApiException;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Day swaps with a make-up working day (BR-ATT-004, hoán đổi ngày làm việc): per legal entity, optionally narrowed to
 * a location and / or an employee category. Schedule resolution ({@link WorkScheduleResolver}) applies a swap to an
 * employee only when, in that employee's own schedule, {@code offDate} is a WORK day and {@code workDate} is not; the
 * make-up day takes the shift of the swapped day. A swap is pay-neutral (no holiday code, same standard days).
 *
 * <p>Both dates must lie outside CLOSED / LOCKED attendance periods of the legal entity (reopen first): a swap never
 * becomes a retro delta. A swap is never edited: cancel it (with a reason) and create a new one. Each change publishes
 * {@code att.DaySwapChanged}; the open days of the legal entity's employees are recomputed after commit.
 */
@Service
public class DaySwapService {

    public record SwapInput(UUID legalEntityId, UUID locationId, String employeeCategoryCode, LocalDate offDate,
            LocalDate workDate, String nameVi, String nameEn, String reasonText, String legalRef) {
    }

    public record SwapView(UUID id, UUID legalEntityId, UUID locationId, String employeeCategoryCode,
            LocalDate offDate, LocalDate workDate, String nameVi, String nameEn, String reasonText, String legalRef,
            String status, String cancelReason, int version) {
    }

    private final DaySwapStore store;
    private final AttOutbox outbox;
    private final AuthorizationService authz;
    private final AuditLog audit;

    DaySwapService(DaySwapStore store, AttOutbox outbox, AuthorizationService authz, AuditLog audit) {
        this.store = store;
        this.outbox = outbox;
        this.authz = authz;
        this.audit = audit;
    }

    @AttTransactional(readOnly = true)
    public List<SwapView> list(UUID legalEntityId, LocalDate from, LocalDate to, boolean includeCancelled) {
        if (legalEntityId == null || from == null || to == null || to.isBefore(from)) {
            throw invalid("legal-entity-and-range-required", "Give the legal entity and a date range from <= to");
        }
        require(AttendancePermissions.DAY_SWAP_VIEW, legalEntityId);
        return store.list(legalEntityId, from, to, includeCancelled).stream().map(DaySwapService::view).toList();
    }

    @AttTransactional
    public SwapView create(SwapInput in) {
        if (in.legalEntityId() == null || in.offDate() == null || in.workDate() == null) {
            throw invalid("day-swap-incomplete", "The legal entity, the day off and the make-up day are required");
        }
        require(AttendancePermissions.DAY_SWAP_UPDATE, in.legalEntityId());
        if (in.offDate().equals(in.workDate())) {
            throw invalid("day-swap-same-date", "The day off and the make-up day differ");
        }
        if (Math.abs(in.offDate().toEpochDay() - in.workDate().toEpochDay()) > 62) {
            throw invalid("day-swap-too-far", "The make-up day lies at most 62 days from the day off");
        }
        if (in.reasonText() == null || in.reasonText().isBlank()) {
            throw invalid("reason-required", "Give the reason of the swap");
        }
        requireOpen(in.legalEntityId(), in.offDate(), in.workDate());
        // a day may not be the day off of one swap and the make-up day of another in the same scope
        for (SwapRow other : store.list(in.legalEntityId(), min(in.offDate(), in.workDate()).minusDays(62),
                max(in.offDate(), in.workDate()).plusDays(62), false)) {
            boolean sameScope = java.util.Objects.equals(other.data().locationId(), in.locationId())
                    && java.util.Objects.equals(other.data().employeeCategoryCode(),
                            ScheduleInputs.upperOrNull(in.employeeCategoryCode()));
            boolean crossing = other.data().offDate().equals(in.workDate())
                    || other.data().workDate().equals(in.offDate())
                    || other.data().offDate().equals(in.offDate()) || other.data().workDate().equals(in.workDate());
            if (sameScope && crossing) {
                throw ApiException.conflict("day-swap-overlap", "An active day swap of the same scope already uses "
                        + "one of these dates (" + other.data().offDate() + " / " + other.data().workDate() + ")");
            }
        }
        UUID id = store.insert(new SwapData(in.legalEntityId(), in.locationId(),
                ScheduleInputs.upperOrNull(in.employeeCategoryCode()), in.offDate(), in.workDate(),
                ScheduleInputs.name(in.nameVi()), ScheduleInputs.optionalText(in.nameEn()), in.reasonText().strip(),
                ScheduleInputs.optionalText(in.legalRef())));
        SwapRow row = store.find(id).orElseThrow();
        publish(row, "CREATED");
        return view(row);
    }

    @AttTransactional
    public SwapView cancel(UUID id, String reason, int version) {
        SwapRow row = store.find(id).orElseThrow(() -> ApiException.notFound("Day swap", id));
        require(AttendancePermissions.DAY_SWAP_UPDATE, row.data().legalEntityId());
        if (reason == null || reason.isBlank()) {
            throw invalid("reason-required", "Give the reason of the cancellation");
        }
        if (!"ACTIVE".equals(row.status())) {
            throw ApiException.conflict("day-swap-cancelled", "The day swap is already cancelled");
        }
        requireOpen(row.data().legalEntityId(), row.data().offDate(), row.data().workDate());
        if (!store.cancel(id, reason.strip(), version)) {
            throw ScheduleInputs.stale("day swap");
        }
        SwapRow after = store.find(id).orElseThrow();
        publish(after, "CANCELLED");
        return view(after);
    }

    // ------------------------------------------------------------------------------------------------ helpers

    private void requireOpen(UUID legalEntityId, LocalDate a, LocalDate b) {
        if (store.inFrozenPeriod(legalEntityId, List.of(a, b))) {
            throw ApiException.conflict("period-closed", "A date of the swap lies in a CLOSED or LOCKED attendance"
                    + " period of the legal entity; reopen the period first");
        }
    }

    private void publish(SwapRow r, String change) {
        SwapData d = r.data();
        outbox.publish(new DaySwapChanged(TenantContext.current().tenantId(), d.legalEntityId(), r.id(), change,
                d.locationId(), d.employeeCategoryCode(), d.offDate(), d.workDate()));
        audit.record(new BusinessAction("DAY_SWAP_" + change, "att", "day_swap", r.id(), d.legalEntityId(),
                Map.of("offDate", d.offDate().toString(), "workDate", d.workDate().toString())));
    }

    private void require(String permission, UUID legalEntityId) {
        if (!authz.can(permission, new AuthorizationTarget.LegalEntity(legalEntityId))) {
            throw new ApiException(HttpStatus.FORBIDDEN, "legal-entity-not-in-scope",
                    "Legal entity " + legalEntityId + " is outside your data scope");
        }
    }

    private static LocalDate min(LocalDate a, LocalDate b) {
        return a.isBefore(b) ? a : b;
    }

    private static LocalDate max(LocalDate a, LocalDate b) {
        return a.isAfter(b) ? a : b;
    }

    static SwapView view(SwapRow r) {
        SwapData d = r.data();
        return new SwapView(r.id(), d.legalEntityId(), d.locationId(), d.employeeCategoryCode(), d.offDate(),
                d.workDate(), d.nameVi(), d.nameEn(), d.reasonText(), d.legalRef(), r.status(), r.cancelReason(),
                r.version());
    }
}
