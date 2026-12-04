package vn.yourhrm.payroll.internal.domain.settlement;

import static org.assertj.core.api.Assertions.assertThat;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.List;
import org.junit.jupiter.api.Test;
import vn.yourhrm.payroll.internal.domain.settlement.Severance.Result;
import vn.yourhrm.payroll.internal.domain.settlement.Severance.Rules;
import vn.yourhrm.payroll.internal.domain.settlement.Severance.Salary;
import vn.yourhrm.payroll.internal.domain.settlement.Severance.ServicePeriod;

/** US-PAY-088 (decision P14-05): severance service and amount; rule values are test examples [verify-legal]. */
class SeveranceTest {

    static final Rules RULES = new Rules(new BigDecimal("0.5"), new BigDecimal("6"), new BigDecimal("2"), 6);

    @Test
    void monthsAndYearsRoundToHalfYears() {
        assertThat(Severance.months(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 12, 31)))
                .isEqualByComparingTo("12");
        assertThat(Severance.months(LocalDate.of(2020, 1, 1), LocalDate.of(2020, 1, 15)))
                .isEqualByComparingTo("0.50");
        assertThat(Severance.years(new BigDecimal("30"), new BigDecimal("6"))).isEqualByComparingTo("2.5");
        assertThat(Severance.years(new BigDecimal("31"), new BigDecimal("6"))).isEqualByComparingTo("3");
        assertThat(Severance.years(new BigDecimal("24"), new BigDecimal("6"))).isEqualByComparingTo("2");
        assertThat(Severance.years(BigDecimal.ZERO, new BigDecimal("6"))).isEqualByComparingTo("0");
    }

    @Test
    void theBasisIsTheAverageOfTheSixMonthsBeforeIncludingTheOpeningHistory() {
        List<Salary> history = List.of(new Salary(LocalDate.of(2020, 1, 1), LocalDate.of(2026, 11, 1),
                new BigDecimal("18000000")), new Salary(LocalDate.of(2026, 11, 1), null, new BigDecimal("24000000")));
        // Aug..Jan before a February termination: 3 x 18M + 3 x 24M
        assertThat(Severance.basis(history, LocalDate.of(2027, 2, 15), 6)).isEqualByComparingTo("21000000");
    }

    @Test
    void serviceLessPaidPeriodsAndUnemploymentInsuranceMonths() {
        List<ServicePeriod> periods = List.of(
                new ServicePeriod("RECOGNISED_PRIOR", LocalDate.of(2005, 1, 1), LocalDate.of(2008, 12, 31)),
                new ServicePeriod("WORKED", LocalDate.of(2009, 1, 1), LocalDate.of(2010, 12, 31)),
                new ServicePeriod("PAID_SEVERANCE", LocalDate.of(2005, 1, 1), LocalDate.of(2005, 12, 31)),
                new ServicePeriod("EXCLUDED", LocalDate.of(2009, 1, 1), LocalDate.of(2009, 6, 30)));
        List<Salary> salary = List.of(new Salary(LocalDate.of(2005, 1, 1), null, new BigDecimal("10000000")));
        Result r = Severance.compute("SEVERANCE", periods, new BigDecimal("40"), salary, LocalDate.of(2011, 1, 1),
                RULES);
        // 72 months of service - 12 paid - 6 excluded - 40 UI = 14 months = 1.5 years (2 remaining months <= 6)
        assertThat(r.serviceMonths()).isEqualByComparingTo("72");
        assertThat(r.countedMonths()).isEqualByComparingTo("14");
        assertThat(r.countedYears()).isEqualByComparingTo("1.5");
        assertThat(r.amount()).isEqualByComparingTo("7500000");
        // the job-loss allowance is never below the minimum months
        Result j = Severance.compute("JOB_LOSS", periods, new BigDecimal("70"), salary, LocalDate.of(2011, 1, 1),
                RULES);
        assertThat(j.countedMonths()).isEqualByComparingTo("0");
        assertThat(j.amount()).isEqualByComparingTo("20000000");
    }

    @Test
    void theMonthsPaidAreYearsTimesTheRateWithTheJobLossMinimum() {
        assertThat(Severance.allowanceMonths("SEVERANCE", new BigDecimal("3.5"), RULES)).isEqualByComparingTo("1.75");
        Rules jobLoss = new Rules(BigDecimal.ONE, new BigDecimal("6"), new BigDecimal("2"), 6);
        assertThat(Severance.allowanceMonths("JOB_LOSS", new BigDecimal("1.5"), jobLoss)).isEqualByComparingTo("2");
        assertThat(Severance.allowanceMonths("JOB_LOSS", new BigDecimal("4"), jobLoss)).isEqualByComparingTo("4");
    }
}
