package vn.yourhrm.people.api;

import java.time.LocalDate;
import java.util.List;
import java.util.UUID;

/**
 * Dev1 ppl-p2, BR-PPL-039: what People needs from Core's reorganisation packages (BR-CORE-02x): the employee mappings
 * of an activated package and the reply when People has moved the employees.
 *
 * <p>Implemented by {@code CoreReorgPackageSource} over {@code vn.yourhrm.core.api.ReorgMappings}
 * ({@code employeeMappings(packageId)}, {@code mappingCompleted(packageId, moved, failures)} in a Core transaction after
 * People's commit). {@link #NONE} (no package has mappings) only applies without Core.
 */
public interface ReorgPackageSource {

    /**
     * One employee of the package: the assignment line to move and its target. {@code toOrgUnitId} null = the mapping
     * is incomplete (the row fails as {@code mapping-missing} and HR fixes it). {@code effectiveDate} null = the
     * package's date.
     */
    record EmployeeMapping(UUID mappingId, UUID employmentId, UUID assignmentKey, UUID fromOrgUnitId,
            UUID toOrgUnitId, UUID toPositionId, LocalDate effectiveDate, String status) {
    }

    /** An employee People could not move, with the error code. */
    record Failure(UUID employmentId, String error) {
    }

    boolean available();

    List<EmployeeMapping> employeeMappings(UUID packageId);

    /** People's reply to Core (the package shows the mapping as done, or the fix list). */
    void mappingCompleted(UUID packageId, int moved, List<Failure> failures);

    ReorgPackageSource NONE = new ReorgPackageSource() {
        @Override
        public boolean available() {
            return false;
        }

        @Override
        public List<EmployeeMapping> employeeMappings(UUID packageId) {
            return List.of();
        }

        @Override
        public void mappingCompleted(UUID packageId, int moved, List<Failure> failures) {
        }
    };
}
