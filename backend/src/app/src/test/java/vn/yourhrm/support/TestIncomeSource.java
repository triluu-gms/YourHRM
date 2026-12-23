package vn.yourhrm.support;

import java.math.BigDecimal;
import java.time.YearMonth;
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import vn.yourhrm.people.internal.application.documents.IncomeConfirmationSource;

/** Fake payroll income (Dev2 ppl-p2, BR-PPL-132): 25,000,000 gross / 21,500,000 net VND every month asked. */
public class TestIncomeSource implements IncomeConfirmationSource {

    @Override
    public List<MonthIncome> income(UUID employmentId, YearMonth from, YearMonth to) {
        List<MonthIncome> out = new ArrayList<>();
        for (YearMonth m = from; !m.isAfter(to); m = m.plusMonths(1)) {
            out.add(new MonthIncome(m, new BigDecimal("25000000"), new BigDecimal("21500000"), "VND"));
        }
        return out;
    }
}
