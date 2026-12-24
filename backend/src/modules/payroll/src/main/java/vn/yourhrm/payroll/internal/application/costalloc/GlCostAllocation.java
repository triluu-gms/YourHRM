package vn.yourhrm.payroll.internal.application.costalloc;

import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.stream.Collectors;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.costalloc.GlCostSplit;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;
import vn.yourhrm.payroll.internal.infra.costalloc.CostAllocStore;

/**
 * The hook of the GL journal into the cost allocation (BR-PAY-114): the run's result lines split by its allocation;
 * unchanged when the run was never allocated (Phase 1 behaviour). Runs in the caller's transaction.
 */
@Component
public class GlCostAllocation {

    private final CostAllocStore store;

    GlCostAllocation(CostAllocStore store) {
        this.store = store;
    }

    public List<ResultLine> split(UUID runId, List<ResultLine> lines) {
        Map<UUID, List<GlCostSplit.Share>> shares = store.allocationByEmployment(runId).entrySet().stream()
                .collect(Collectors.toMap(Map.Entry::getKey, e -> e.getValue().stream()
                        .map(a -> new GlCostSplit.Share(a.costCentreId(), a.projectCode(), a.pct())).toList()));
        return GlCostSplit.split(lines, shares);
    }
}
