package vn.yourhrm.core.api;

import java.time.LocalDate;
import java.util.UUID;

/**
 * BR-CORE-104 for owner modules: sets the retention anchor of documents whose retention runs from an event the owner
 * knows (employment end for {@code EMPLOYEE_FILE}). Runs in the caller's tenant transaction, without a user permission
 * check (the owner module has decided). CORE-INTEGRATE: People should call {@link #anchorSubject} on
 * {@code people.EmployeeTerminated} (and clear it on a rehire with {@code null}).
 */
public interface DocumentRetention {

    /**
     * Sets {@code anchorDate} on every non-purged document of {@code subjectPersonId} in {@code retentionClass} and
     * recomputes their due date; returns the number of documents changed. {@code null} clears the anchor (kept).
     */
    int anchorSubject(UUID subjectPersonId, String retentionClass, LocalDate anchorDate);
}
