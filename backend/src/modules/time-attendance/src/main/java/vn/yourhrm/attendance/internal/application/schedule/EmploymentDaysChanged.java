package vn.yourhrm.attendance.internal.application.schedule;

import java.time.LocalDate;
import java.util.UUID;

/**
 * In-process event inside T&amp;A only: a People fact that changes how the days {@code [from, to]} (inclusive;
 * {@code to} null = up to today) of the employment are processed, without a schedule change: a contract suspension
 * (ATT-039) or the person's nationality (foreign-worker holidays, ATT-005). Daily processing recomputes those days
 * after commit; CLOSED days stay frozen and LOCKED days become retro requests, as for every recalculation.
 *
 * @param cause SUSPENSION or NATIONALITY
 */
public record EmploymentDaysChanged(UUID tenantId, UUID employmentId, LocalDate from, LocalDate to, String cause) {
}
