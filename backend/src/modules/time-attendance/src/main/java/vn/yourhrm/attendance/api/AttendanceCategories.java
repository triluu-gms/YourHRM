package vn.yourhrm.attendance.api;

import java.util.SortedSet;

/**
 * The Attendance Result categories (BRD 04 §7.3) the current tenant's T&amp;A can produce: the fixed vocabulary of the
 * result rules, the overtime and trip sub-categories, {@code SHIFT_COUNT.<group>} of the tenant's shift groups and the
 * payroll categories of the tenant's (and the platform's) attendance codes. Payroll validates {@code ATT("...")} in a
 * formula against it when the formula is saved (BR-PAY-005, US-PAY-003, decision P9-03) and offers it for
 * autocomplete. Read-only; runs in T&amp;A's own transaction for the tenant of the current {@code TenantContext}.
 */
public interface AttendanceCategories {

    SortedSet<String> categories();
}
