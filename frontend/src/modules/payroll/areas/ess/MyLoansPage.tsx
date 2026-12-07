import { Card, Collapse, Empty, Space, Statistic } from 'antd';
import { useTranslation } from 'react-i18next';
import { PageHeader, ProblemAlert } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { runMonth } from '../../common';
import { LoanSchedule, LoanStatusTag } from '../loans/components';
import { LOANS_NS } from '../loans/i18n';
import { useMyLoans } from './queries';
import { EmploymentBar, useEssEmployment } from './shared';
import { PAY_ESS_NS } from './i18n';

/** "My loans" (US-PAY-090): the employee's loans and advances with their schedule and movements. */
export function MyLoansPage() {
  const { t } = useTranslation(PAY_ESS_NS);
  const { t: tl } = useTranslation(LOANS_NS);
  const choice = useEssEmployment();
  const q = useMyLoans(choice.employmentId);
  const loans = q.data ?? [];
  const owed = loans.filter((l) => l.status === 'ACTIVE' || l.status === 'PAUSED').reduce((s, l) => s + l.outstanding, 0);

  return (
    <div>
      <PageHeader title={t('loans.title')} subTitle={t('loans.subTitle')} extra={<EmploymentBar choice={choice} />} />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {q.data ? (
        loans.length === 0 ? (
          <Empty description={t('loans.empty')} />
        ) : (
          <>
            <Card size="small" style={{ marginBottom: 16 }}>
              <Statistic title={t('loans.owed')} value={owed} formatter={(v) => formatMoney(Number(v))} />
            </Card>
            <Collapse
              items={loans.map((l) => ({
                key: l.id,
                label: (
                  <Space wrap>
                    <code>{l.loanNo}</code>
                    {tl(`loanType.${l.loanType}`, { defaultValue: l.loanType })}
                    <LoanStatusTag status={l.status} />
                    <span>{t('loans.line', { principal: formatMoney(l.principal), outstanding: formatMoney(l.outstanding), month: runMonth(l.startMonth) })}</span>
                  </Space>
                ),
                children: <LoanSchedule schedule={l.schedule ?? []} transactions={l.transactions ?? []} />,
              }))}
            />
          </>
        )
      ) : null}
    </div>
  );
}
