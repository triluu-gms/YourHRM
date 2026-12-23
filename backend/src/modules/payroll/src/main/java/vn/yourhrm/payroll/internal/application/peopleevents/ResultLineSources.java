package vn.yourhrm.payroll.internal.application.peopleevents;

import java.time.LocalDate;
import java.util.Collection;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.infra.peopleevents.PeopleEventStore;

/**
 * Traceability of People-sourced amounts on the result lines (BR-PAY-086): for the employments of a run chunk, the
 * People sources ({@code type}, {@code id}) of their variable inputs and deduction orders per component code. The run
 * calculator adds them to {@code result_line.source_ref.sources}; amounts are not affected. Runs in the caller's
 * Payroll transaction.
 */
@Component
public class ResultLineSources {

    private final PeopleEventStore store;

    ResultLineSources(PeopleEventStore store) {
        this.store = store;
    }

    @vn.yourhrm.payroll.internal.infra.PayTransactional(readOnly = true)
    public Map<UUID, Map<String, List<Map<String, Object>>>> sources(UUID payPeriodId, LocalDate periodMonth,
            String runType, Collection<UUID> employmentIds) {
        if (payPeriodId == null || employmentIds.isEmpty()) {
            return Map.of();
        }
        return store.sources(payPeriodId, periodMonth, RunTypes.inputRunType(runType), employmentIds);
    }
}
