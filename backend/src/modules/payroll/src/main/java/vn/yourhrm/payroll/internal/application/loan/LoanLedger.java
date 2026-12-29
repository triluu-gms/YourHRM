package vn.yourhrm.payroll.internal.application.loan;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.stereotype.Component;
import tools.jackson.core.type.TypeReference;
import tools.jackson.databind.json.JsonMapper;
import vn.yourhrm.payroll.internal.domain.loan.LoanInterest;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore;
import vn.yourhrm.payroll.internal.infra.loan.LoanStore.Instalment;

/**
 * Applies money to the instalments of a loan and takes it back (US-PAY-089): payroll recoveries settle the earliest
 * open instalments first; early repayments shorten the plan from its last instalment (P12-04); a reversal (run
 * unlock) takes back exactly what a movement settled. Instalment status: DEDUCTED when fully paid, PARTIAL when part
 * paid, CARRIED when due by the recorded period and still unpaid, otherwise SCHEDULED. Runs in the caller's
 * transaction.
 */
@Component
class LoanLedger {

    private final LoanStore store;
    private final JsonMapper json;

    LoanLedger(LoanStore store, JsonMapper json) {
        this.store = store;
        this.json = json;
    }

    /** Settles {@code amount} on the earliest open instalments; open ones due by {@code month} become CARRIED. */
    String allocateForward(UUID loanId, BigDecimal amount, LocalDate month, UUID runId) {
        List<long[]> parts = new ArrayList<>();
        List<BigDecimal> amounts = new ArrayList<>();
        BigDecimal left = amount;
        for (Instalment i : store.schedule(loanId)) {
            if ("WAIVED".equals(i.status())) {
                continue;
            }
            BigDecimal take = left.min(i.open()).max(BigDecimal.ZERO);
            BigDecimal deducted = i.deducted().add(take);
            boolean touched = take.signum() > 0 || (i.open().signum() > 0 && !i.dueMonth().isAfter(month));
            if (touched) {
                store.updateInstalment(i.id(), i.dueMonth(), deducted, status(i.principal(), deducted, i.dueMonth(),
                        month), take.signum() > 0 ? runId : i.runId());
            }
            if (take.signum() > 0) {
                parts.add(new long[] {i.installmentNo()});
                amounts.add(take);
                left = left.subtract(take);
            }
        }
        return allocations(parts, amounts);
    }

    /** Settles {@code amount} on the last open instalments first (early repayment shortens the plan). */
    String allocateBackward(UUID loanId, BigDecimal amount) {
        List<Instalment> rows = new ArrayList<>(store.schedule(loanId));
        java.util.Collections.reverse(rows);
        List<long[]> parts = new ArrayList<>();
        List<BigDecimal> amounts = new ArrayList<>();
        BigDecimal left = amount;
        for (Instalment i : rows) {
            if (left.signum() <= 0) {
                break;
            }
            if ("WAIVED".equals(i.status()) || i.open().signum() <= 0) {
                continue;
            }
            BigDecimal take = left.min(i.open());
            BigDecimal deducted = i.deducted().add(take);
            store.updateInstalment(i.id(), i.dueMonth(), deducted, deducted.compareTo(i.principal()) >= 0
                    ? "DEDUCTED" : "PARTIAL", i.runId());
            parts.add(new long[] {i.installmentNo()});
            amounts.add(take);
            left = left.subtract(take);
        }
        return allocations(parts, amounts);
    }

    /**
     * Settles {@code amount} on every open instalment in proportion to what it still owes (decision PAY-P2-28, early
     * repayment of a REDUCING-balance loan: the plan keeps its instalments, each one gets smaller).
     */
    String allocateProRata(UUID loanId, BigDecimal amount) {
        List<Instalment> open = store.schedule(loanId).stream()
                .filter(i -> !"WAIVED".equals(i.status()) && i.open().signum() > 0).toList();
        List<BigDecimal> take = LoanInterest.proRata(
                open.stream().map(Instalment::open).toList(), amount);
        List<long[]> parts = new ArrayList<>();
        List<BigDecimal> amounts = new ArrayList<>();
        for (int k = 0; k < open.size(); k++) {
            Instalment i = open.get(k);
            BigDecimal t = take.get(k);
            if (t.signum() <= 0) {
                continue;
            }
            BigDecimal deducted = i.deducted().add(t);
            store.updateInstalment(i.id(), i.dueMonth(), deducted, deducted.compareTo(i.principal()) >= 0
                    ? "DEDUCTED" : "PARTIAL", i.runId());
            parts.add(new long[] {i.installmentNo()});
            amounts.add(t);
        }
        return allocations(parts, amounts);
    }

    /** Takes back what a movement settled (its allocations JSON). */
    void deallocate(UUID loanId, String allocationsJson) {
        List<Map<String, Object>> parts = json.readValue(allocationsJson == null ? "[]" : allocationsJson,
                new TypeReference<List<Map<String, Object>>>() {
                });
        for (Instalment i : store.schedule(loanId)) {
            for (Map<String, Object> p : parts) {
                if (((Number) p.get("installmentNo")).intValue() == i.installmentNo()) {
                    BigDecimal back = new BigDecimal(p.get("amount").toString());
                    BigDecimal deducted = i.deducted().subtract(back).max(BigDecimal.ZERO);
                    store.updateInstalment(i.id(), i.dueMonth(), deducted, deducted.signum() == 0 ? "SCHEDULED"
                            : "PARTIAL", i.runId());
                }
            }
        }
    }

    static String status(BigDecimal principal, BigDecimal deducted, LocalDate due, LocalDate month) {
        if (deducted.compareTo(principal) >= 0) {
            return "DEDUCTED";
        }
        if (deducted.signum() > 0) {
            return "PARTIAL";
        }
        return !due.isAfter(month) ? "CARRIED" : "SCHEDULED";
    }

    private static String allocations(List<long[]> parts, List<BigDecimal> amounts) {
        StringBuilder sb = new StringBuilder("[");
        for (int k = 0; k < parts.size(); k++) {
            if (k > 0) {
                sb.append(',');
            }
            sb.append("{\"installmentNo\":").append(parts.get(k)[0]).append(",\"amount\":")
                    .append(amounts.get(k).toPlainString()).append('}');
        }
        return sb.append(']').toString();
    }
}
