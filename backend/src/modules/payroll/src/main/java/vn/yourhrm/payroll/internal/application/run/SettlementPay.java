package vn.yourhrm.payroll.internal.application.run;

import java.math.BigDecimal;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.stereotype.Component;
import vn.yourhrm.attendance.api.LeaveSettlements;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.Adjustment;
import vn.yourhrm.payroll.internal.domain.calc.CalcInput.SalaryTerms;
import vn.yourhrm.payroll.internal.domain.run.RunTypes;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems.Item;
import vn.yourhrm.payroll.internal.infra.settlement.SettlementStore;
import vn.yourhrm.payroll.internal.infra.run.RunStore.RunRow;

/**
 * The items of the final settlement a FINAL_SETTLEMENT run pays (US-PAY-087, decision P14-04): the computed ones
 * (leave payout / recovery from T&amp;A's leave settlement, notice, severance) are worked out at the snapshot and written
 * back to the settlement, the manual ones are taken as entered; all become kernel adjustments of the run.
 */
@Component
class SettlementPay {

    /** What the snapshot of the leaver carries. */
    record Outcome(List<Adjustment> adjustments, List<Map<String, Object>> items) {
        static final Outcome NONE = new Outcome(List.of(), List.of());
    }

    private final SettlementStore store;
    private final RunSupport support;
    private final ObjectProvider<LeaveSettlements> leave;
    // Dev2 pay-p2: prorated 13th month of the termination year (BR-PAY-077 P2, R2-14)
    private final vn.yourhrm.payroll.internal.application.bonus.SettlementBonus bonus;

    SettlementPay(SettlementStore store, RunSupport support, ObjectProvider<LeaveSettlements> leave,
            vn.yourhrm.payroll.internal.application.bonus.SettlementBonus bonus) {
        this.bonus = bonus;
        this.store = store;
        this.support = support;
        this.leave = leave;
    }

    @SuppressWarnings("unchecked")
    Outcome items(RunRow run, UUID employmentId, CalcInput in) {
        if (!RunTypes.FINAL_SETTLEMENT.equals(run.runType()) || run.finalSettlementId() == null) {
            return Outcome.NONE;
        }
        SettlementStore.Row s = store.get(run.finalSettlementId(), false).orElse(null);
        if (s == null || !employmentId.equals(s.employmentId())) {
            return Outcome.NONE;
        }
        BigDecimal base = null;
        for (SalaryTerms t : in.salaries()) {
            if (!t.validFrom().isAfter(s.terminationDate())) {
                base = t.base();
            }
        }
        BigDecimal encash = BigDecimal.ZERO;
        BigDecimal recover = BigDecimal.ZERO;
        LeaveSettlements api = leave.getIfAvailable();
        if (api != null) {
            LeaveSettlements.Settlement ls = api.settlement(employmentId);
            if (ls != null) {
                for (LeaveSettlements.Line l : ls.lines()) {
                    encash = encash.add(l.encashDays());
                    recover = recover.add(l.recoverDays());
                }
            }
        }
        boolean allowance = "SEVERANCE".equals(s.severanceKind()) || "JOB_LOSS".equals(s.severanceKind());
        BigDecimal severance = allowance ? s.severanceAmount() : null;
        List<Item> all = new ArrayList<>(SettlementItems.computed(base, in.period().stdDays(), encash, recover,
                s.initiatedBy(), s.noticeShortfallDays(), severance, s.severanceKind()));
        all.addAll(bonus.items(employmentId, run.legalEntityId(), s.terminationDate()));   // Dev2 pay-p2
        List<Map<String, Object>> stored = new ArrayList<>();
        for (Item i : all) {
            stored.add(map(i));
        }
        List<Map<String, Object>> current = s.itemsJson() == null ? List.of() : support.read(s.itemsJson(),
                List.class);
        for (Map<String, Object> m : current) {
            if ("MANUAL".equals(m.get("source"))) {
                stored.add(m);
                all.add(new Item((String) m.get("code"), (String) m.get("kind"), RunSupport.decimal(m.get("amount")),
                        null, "MANUAL", (String) m.get("note")));
            }
        }
        store.items(s.id(), support.json(stored));
        return new Outcome(SettlementItems.adjustments(all, in.period().start(), in.period().end()),
                all.stream().map(i -> {
                    Map<String, Object> h = new LinkedHashMap<>();
                    h.put("code", i.code());
                    h.put("amount", i.amount());
                    return h;
                }).toList());
    }

    private static Map<String, Object> map(Item i) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("code", i.code());
        m.put("kind", i.kind());
        m.put("amount", i.amount());
        m.put("taxable", i.taxable());
        m.put("source", i.source());
        m.put("note", i.note());
        return m;
    }
}
