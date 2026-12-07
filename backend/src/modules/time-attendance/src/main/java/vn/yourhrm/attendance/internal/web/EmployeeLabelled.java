package vn.yourhrm.attendance.internal.web;

import com.fasterxml.jackson.annotation.JsonUnwrapped;
import java.time.LocalDate;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.Function;
import vn.yourhrm.attendance.internal.application.EmploymentLabels;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeLabel;

/**
 * A row of a T&amp;A screen with the employee's number and (masked) name next to its {@code employmentId}
 * (FE-BUG-005/006): the row's own fields stay at the top level, {@code employeeNo} / {@code employeeName} are added,
 * null when the caller cannot see the employee in People.
 */
public record EmployeeLabelled<T>(@JsonUnwrapped T row, String employeeNo, String employeeName) {

    static final ZoneId VN = ZoneId.of("Asia/Ho_Chi_Minh");

    /** Labels every row in one People read. */
    public static <T> List<EmployeeLabelled<T>> of(List<T> rows, Function<T, UUID> employmentId,
            EmploymentLabels labels) {
        Map<UUID, EmployeeLabel> byId = labels.of(rows.stream().map(employmentId).toList(), LocalDate.now(VN));
        return rows.stream().map(r -> {
            EmployeeLabel l = byId.get(employmentId.apply(r));
            return new EmployeeLabelled<>(r, l == null ? null : l.employeeNo(), l == null ? null : l.fullName());
        }).toList();
    }

    public static <T> EmployeeLabelled<T> of(T row, UUID employmentId, EmploymentLabels labels) {
        return of(List.of(row), r -> employmentId, labels).getFirst();
    }
}
