package vn.yourhrm.payroll.internal.domain.costalloc;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import vn.yourhrm.payroll.internal.domain.gl.GlJournalBuilder.ResultLine;

/**
 * Splits the GL result lines of a run by its cost allocation (BR-PAY-114): each cost line (kinds
 * {@link CostAllocator#COST_KINDS}) of an allocated employee becomes one line per share, with the share's cost centre
 * and project and its part of the amount (whole VND, the parts add up to the line). Other lines (deductions, PIT, net,
 * employee contributions) and employees without allocation stay as they are. Pure.
 */
public final class GlCostSplit {

    /** A share of an employee's cost: the target and its percentage. */
    public record Share(UUID costCentreId, String projectCode, BigDecimal pct) {
    }

    private GlCostSplit() {
    }

    public static List<ResultLine> split(List<ResultLine> lines, Map<UUID, List<Share>> byEmployment) {
        if (byEmployment.isEmpty()) {
            return lines;
        }
        List<ResultLine> out = new ArrayList<>(lines.size());
        for (ResultLine l : lines) {
            List<Share> shares = byEmployment.get(l.employmentId());
            if (shares == null || shares.isEmpty() || l.amount() == null || !CostAllocator.COST_KINDS
                    .contains(l.kind())) {
                out.add(l);
                continue;
            }
            List<BigDecimal> parts = CostAllocator.split(l.amount(), shares.stream().map(Share::pct).toList());
            for (int i = 0; i < shares.size(); i++) {
                if (parts.get(i).signum() != 0) {
                    out.add(l.allocated(parts.get(i), shares.get(i).costCentreId(), shares.get(i).projectCode()));
                }
            }
        }
        return out;
    }
}
