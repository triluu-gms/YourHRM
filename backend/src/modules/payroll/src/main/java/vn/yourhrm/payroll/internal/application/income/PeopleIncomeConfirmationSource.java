package vn.yourhrm.payroll.internal.application.income;

import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.YearMonth;
import java.util.List;
import java.util.UUID;
import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.stereotype.Component;
import vn.yourhrm.payroll.internal.infra.PayDb;
import vn.yourhrm.payroll.internal.infra.PayTransactional;
import vn.yourhrm.people.api.IncomeConfirmationSource;
import vn.yourhrm.shared.common.tenancy.TenantContext;

/**
 * Payroll's implementation of People's {@link IncomeConfirmationSource} SPI (IN-20, BR-PPL-132; PAY-P2C-06): the paid
 * income of one employment per month, for income confirmation letters.
 *
 * <ul>
 *   <li>Runs: every run type (REGULAR, BONUS, OFFCYCLE, CORRECTION incl. retro and reversals, FINAL_SETTLEMENT) of the
 *       employment whose money was paid: PAID or CLOSED, and REVERSED (a run is reversed only once PAID or CLOSED). The
 *       reversal run is PAID with negated amounts, so the original and its reversal cancel out. COMPARISON runs are
 *       never paid and are excluded; casual payees have no employment.</li>
 *   <li>Month: of the payment date ({@code payment_date}, else the day it was marked paid in Vietnam time, else the
 *       period month), which matches the PIT documents.</li>
 *   <li>{@code gross} = {@code run_employee.gross_amount} (earnings before SI and PIT), {@code net} =
 *       {@code net_amount} (take-home pay), currency VND. Only the two totals (data minimisation). Months with no paid
 *       run give no row, nor does a month where a run and its reversal cancel out to zero.</li>
 * </ul>
 *
 * <p>Read in a read-only Payroll transaction. People checks the permission and the data scope before it calls. On by
 * default; {@code yhrm.payroll.people-income.enabled=false} switches it off and People refuses income confirmations.
 */
@Component
@ConditionalOnProperty(name = "yhrm.payroll.people-income.enabled", havingValue = "true", matchIfMissing = true)
class PeopleIncomeConfirmationSource implements IncomeConfirmationSource {

    private final PayDb db;

    PeopleIncomeConfirmationSource(PayDb db) {
        this.db = db;
    }

    @Override
    @PayTransactional(readOnly = true)
    public List<MonthIncome> income(UUID employmentId, YearMonth from, YearMonth to) {
        if (employmentId == null || from == null || to == null || from.isAfter(to)) {
            return List.of();
        }
        return db.jdbc().sql("""
                        select m.pay_month, sum(m.gross_amount) as gross, sum(m.net_amount) as net
                          from (select date_trunc('month', coalesce(r.payment_date,
                                           (r.paid_at at time zone 'Asia/Ho_Chi_Minh')::date, r.period_month))::date
                                           as pay_month,
                                       e.gross_amount, e.net_amount
                                  from pay.run_employee e
                                  join pay.payroll_run r on r.tenant_id = e.tenant_id and r.id = e.run_id
                                 where e.tenant_id = :t and e.employment_id = :emp
                                   and e.status not in ('EXCLUDED', 'ERROR')
                                   and r.status in ('PAID', 'CLOSED', 'REVERSED')
                                   and r.run_type <> 'COMPARISON') m
                         where m.pay_month between :from and :to
                         group by m.pay_month
                        having sum(m.gross_amount) <> 0 or sum(m.net_amount) <> 0
                         order by m.pay_month""")
                .param("t", TenantContext.current().tenantId()).param("emp", employmentId)
                .param("from", from.atDay(1)).param("to", to.atDay(1))
                .query((rs, n) -> new MonthIncome(YearMonth.from(rs.getObject("pay_month", LocalDate.class)),
                        nz(rs.getBigDecimal("gross")), nz(rs.getBigDecimal("net")), "VND"))
                .list();
    }

    private static BigDecimal nz(BigDecimal v) {
        return v == null ? BigDecimal.ZERO : v;
    }

    @Override
    public String toString() {
        return "Payroll income confirmation source (paid runs per payment month)";
    }
}
