package vn.yourhrm.attendance.internal.application;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.Objects;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeLabel;

/**
 * Employee number and (masked) full name of employments T&amp;A holds only by id (FE-BUG-005/006: lists showed a cut
 * UUID; FE-BUG-009: approval summaries did not say whose request it is). Read from People's
 * {@link EmployeeDirectory#labels} in one query with the caller's own {@code hr.employee.view} scope: an employment
 * outside it, or People not deployed, simply has no label. T&amp;A never stores the name (no PII copy in {@code att}).
 */
@Component
public class EmploymentLabels {

    private static final Logger log = LoggerFactory.getLogger(EmploymentLabels.class);

    private final ObjectProvider<EmployeeDirectory> directory;

    public EmploymentLabels(ObjectProvider<EmployeeDirectory> directory) {
        this.directory = directory;
    }

    /** Labels by employment id; missing entries have no visible label. */
    public Map<UUID, EmployeeLabel> of(Collection<UUID> employmentIds, LocalDate asOf) {
        EmployeeDirectory dir = directory.getIfAvailable();
        List<UUID> ids = employmentIds == null ? List.of()
                : employmentIds.stream().filter(Objects::nonNull).distinct().toList();
        if (dir == null || ids.isEmpty()) {
            return Map.of();
        }
        try {
            Map<UUID, EmployeeLabel> out = new java.util.HashMap<>();
            for (int i = 0; i < ids.size(); i += EmployeeDirectory.MAX_BATCH) {
                out.putAll(dir.labels(ids.subList(i, Math.min(ids.size(), i + EmployeeDirectory.MAX_BATCH)), asOf));
            }
            return out;
        } catch (RuntimeException e) {
            log.warn("Employee labels unavailable: {}", e.getMessage());
            return Map.of();
        }
    }

    /**
     * Whose approval request it is, for the request summary (FE-BUG-009): People's
     * {@link EmployeeDirectory#approvalSubject}, not scoped by the requester. Null when unknown or People is absent.
     */
    public EmployeeLabel subject(UUID employmentId) {
        EmployeeDirectory dir = directory.getIfAvailable();
        if (dir == null || employmentId == null) {
            return null;
        }
        try {
            return dir.approvalSubject(employmentId).orElse(null);
        } catch (RuntimeException e) {
            log.warn("Approval subject label unavailable: {}", e.getMessage());
            return null;
        }
    }

    /** "NV00020 – Lê Kiểm Thử" for one employment, null when not visible. */
    public String text(UUID employmentId, LocalDate asOf) {
        EmployeeLabel l = of(List.of(employmentId), asOf).get(employmentId);
        return l == null ? null : text(l);
    }

    public static String text(EmployeeLabel l) {
        if (l.employeeNo() == null) {
            return l.fullName();
        }
        return l.fullName() == null ? l.employeeNo() : l.employeeNo() + " – " + l.fullName();
    }
}
