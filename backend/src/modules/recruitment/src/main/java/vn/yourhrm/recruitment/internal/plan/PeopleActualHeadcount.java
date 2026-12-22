package vn.yourhrm.recruitment.internal.plan;

import java.time.Instant;
import java.time.LocalDate;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.slf4j.Logger;
import org.slf4j.LoggerFactory;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.people.api.EmployeeDirectory;
import vn.yourhrm.people.api.EmployeeDirectory.AssignmentSummary;
import vn.yourhrm.people.api.EmployeeDirectory.EmployeeSnapshot;

/**
 * C11 from People's {@link EmployeeDirectory}: the employments of the legal entity active on the date, counted on
 * their PRIMARY assignment (org unit, position, FTE). The directory applies the caller's {@code hr.employee.view}
 * scope, so a planner without it sees no actuals ({@link Result#available()} is then still true but counts are
 * partial). REC-INTEGRATE: replace with People's aggregate HC API (C11) once published.
 */
@Component
class PeopleActualHeadcount implements ActualHeadcount {

    private static final Logger log = LoggerFactory.getLogger(PeopleActualHeadcount.class);

    private final ObjectProvider<EmployeeDirectory> directory;

    PeopleActualHeadcount(ObjectProvider<EmployeeDirectory> directory) {
        this.directory = directory;
    }

    @Override
    public Result count(UUID legalEntityId, LocalDate asOf) {
        EmployeeDirectory dir = directory.getIfAvailable();
        if (dir == null) {
            return Result.unavailable();
        }
        Map<Cell, Count> cells = new HashMap<>();
        try {
            int offset = 0;
            while (true) {
                List<EmployeeSnapshot> page = dir.snapshots(legalEntityId, asOf, Instant.now(),
                        EmployeeDirectory.MAX_BATCH, offset);
                for (EmployeeSnapshot s : page) {
                    if (s.employment() == null || !s.employment().activeOn()) {
                        continue;
                    }
                    AssignmentSummary a = s.primaryAssignment();
                    if (a == null || a.orgUnitId() == null) {
                        continue;
                    }
                    cells.merge(new Cell(a.orgUnitId(), a.positionId()), Count.ZERO.plus(a.fte()),
                            (x, y) -> new Count(x.hc() + y.hc(), x.fte().add(y.fte())));
                }
                if (page.size() < EmployeeDirectory.MAX_BATCH) {
                    break;
                }
                offset += page.size();
            }
        } catch (RuntimeException e) {
            log.warn("Actual headcount of legal entity {} on {} unavailable: {}", legalEntityId, asOf, e.getMessage());
            return Result.unavailable();
        }
        return new Result(true, Map.copyOf(cells));
    }
}
