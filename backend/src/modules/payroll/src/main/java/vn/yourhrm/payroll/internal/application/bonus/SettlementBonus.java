package vn.yourhrm.payroll.internal.application.bonus;

import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules;
import vn.yourhrm.payroll.internal.domain.bonus.BonusRules.Result;
import vn.yourhrm.payroll.internal.domain.settlement.SettlementItems.Item;
import vn.yourhrm.payroll.internal.infra.bonus.BonusStore;
import vn.yourhrm.payroll.internal.infra.inbound.ProjectionStore;

/**
 * The hook of the final settlement (BR-PAY-077 P2, R2-14): the prorated 13th month of the termination year, paid as an
 * earning item of the rule's pay component (source {@value #SOURCE}), for each ACTIVE 13th-month rule of the legal
 * entity with {@code settlement_prorata}. No such rule (the default) = no item, as in P1. The rule's own exclusions and
 * minimum service apply; a 13th month of the year already paid through the rule's eligibility list is not paid again.
 */
@Component
public class SettlementBonus {

    public static final String SOURCE = "BONUS_RULE";

    private final BonusStore store;
    private final ProjectionStore projections;

    SettlementBonus(BonusStore store, ProjectionStore projections) {
        this.store = store;
        this.projections = projections;
    }

    /** The items for the leaver whose last day is {@code lastDay}; in the caller's Payroll transaction. */
    public List<Item> items(UUID employmentId, UUID legalEntityId, LocalDate lastDay) {
        List<Item> out = new ArrayList<>();
        if (lastDay == null) {
            return out;
        }
        List<BonusStore.RuleRow> rules = store.settlementRules(legalEntityId, lastDay);
        if (rules.isEmpty()) {
            return out;
        }
        ProjectionStore.ProfileRow p = projections.profile(employmentId).orElse(null);
        if (p == null) {
            return out;
        }
        LocalDate from = LocalDate.of(lastDay.getYear(), 1, 1);
        List<BonusRules.Salary> salaries = projections.salaries(employmentId, from, lastDay).stream()
                .map(s -> new BonusRules.Salary(s.validFrom(), s.validTo(), s.baseSalaryAmount())).toList();
        BonusRules.Facts facts = new BonusRules.Facts(employmentId, p.hireDate(), lastDay, p.workerCategoryCode(),
                p.contractTypeCode(), salaries);
        for (BonusStore.RuleRow rule : rules) {
            boolean paid = store.eligibility(rule.id(), lastDay.getYear(), legalEntityId).stream()
                    .anyMatch(e -> employmentId.equals(e.employmentId()) && "APPLIED".equals(e.status()));
            if (paid) {
                continue;
            }
            Result r = BonusRules.settlement(rule.rule(), facts, lastDay);
            if (r != null && r.eligible() && r.amount().signum() > 0) {
                out.add(new Item(rule.componentCode(), "EARNING", r.amount(), null, SOURCE, rule.nameVi() + " theo tỷ lệ "
                        + r.workedUnits().stripTrailingZeros().toPlainString() + "/12 tháng"));
            }
        }
        return out;
    }
}
