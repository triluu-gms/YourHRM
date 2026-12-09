import { Link } from '@tanstack/react-router';
import { Alert, Button, Empty, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable } from '@/shared/components';
import { monthLabel, pick, type Blocker } from './api';
import { GOLIVE_NS } from './i18n';

/** US-SAAS-063: blockers, with the missing pre-go-live months Payroll reports per employee. */
export function BlockersTable({ blockers }: { blockers: Blocker[] }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const missing = blockers.some((b) => b.code === 'MISSING_MONTHS');
  if (blockers.length === 0) return <Empty image={Empty.PRESENTED_IMAGE_SIMPLE} description={t('plan.noBlockers')} />;
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      {missing ? (
        <Alert
          type="warning"
          showIcon
          message={t('plan.missingMonths')}
          action={
            <Link to="/payroll/opening-balances">
              <Button size="small">{t('plan.payrollOpening')}</Button>
            </Link>
          }
        />
      ) : null}
      <DataTable<Blocker & { i: number }>
        rowKey="i"
        data={blockers.map((b, i) => ({ ...b, i }))}
        size="small"
        columns={[
          {
            title: t('field.blocker'),
            dataIndex: 'code',
            filters: [...new Set(blockers.map((b) => b.code))].map((c) => ({ text: t(`blocker.${c}`, { defaultValue: c }), value: c })),
            onFilter: (v, b) => b.code === v,
            render: (c: string) => <Tag color="red">{t(`blocker.${c}`, { defaultValue: c })}</Tag>,
          },
          { title: t('field.subject'), dataIndex: 'subject', render: (s: string, b) => (b.code === 'STEP_NOT_DONE' ? t(`step.${s}`, { defaultValue: s }) : <code>{s}</code>) },
          { title: t('field.message'), dataIndex: 'messageVi', render: (_: string, b) => pick(i18n.language, b.messageVi, b.messageEn) },
          {
            title: t('field.details'),
            dataIndex: 'details',
            render: (details: string[], b) =>
              b.code === 'UNMAPPED_COLUMNS' || b.code === 'JOB_NOT_COMMITTED' ? (
                details.map((id) => (
                  <Link key={id} to="/core/imports/$jobId" params={{ jobId: id }}>
                    {t('plan.openJob')}
                  </Link>
                ))
              ) : b.code === 'MISSING_MONTHS' ? (
                <Space size={[4, 4]} wrap>
                  {details.map((m) => (
                    <Tag key={m}>{/^\d{4}-\d{2}/.test(m) ? monthLabel(m) : m}</Tag>
                  ))}
                </Space>
              ) : (
                <Typography.Text type="secondary">{details.join(', ')}</Typography.Text>
              ),
          },
        ]}
      />
    </Space>
  );
}
