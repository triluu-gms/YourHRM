import { useState } from 'react';
import { Select, Space, Typography } from 'antd';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PayrollPermissions as P } from '../../permissions';
import type { JobReport } from './api';
import { useJobReports, useRunNightly } from './queries';
import { NS, OutcomeTag, TriggerLabel } from './components';

const LIMITS = [30, 60, 100];

/**
 * Reports of the payroll nightly job (BR-PAY-084, BR-PAY-123; decisions P21-01/P21-02), newest first, with a manual run
 * for holders of `pay.job.run`. Both permissions are tenant-wide only: the backend refuses a narrower scope (403).
 */
export function JobReportsPage() {
  const { t } = useTranslation(NS);
  const [limit, setLimit] = useState(30);
  const reports = useJobReports(limit);
  const canRun = usePermission(P.JOB_RUN);
  const run = useRunNightly();
  const feedback = useFeedback();
  const navigate = useNavigate();

  const runNow = async () => {
    try {
      const r = await run.mutateAsync();
      feedback.done(t('list.ran', { outcome: t(`outcome.${r.outcome}`) }));
      void navigate({ to: '/payroll/jobs/$reportId', params: { reportId: r.id } });
    } catch (e) {
      feedback.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('list.title')}
        subTitle={t('list.subTitle')}
        extra={
          canRun ? (
            <ConfirmButton
              type="primary"
              loading={run.isPending}
              title={t('list.runConfirm')}
              onConfirm={runNow}
            >
              {t('list.runNow')}
            </ConfirmButton>
          ) : null
        }
      >
        <Space>
          <Typography.Text>{t('list.limit')}</Typography.Text>
          <Select
            aria-label={t('list.limit')}
            style={{ width: 100 }}
            value={limit}
            onChange={setLimit}
            options={LIMITS.map((n) => ({ value: n, label: n }))}
          />
        </Space>
      </PageHeader>
      <DataTable<JobReport>
        data={reports.data}
        isLoading={reports.isLoading}
        error={reports.error}
        locale={{ emptyText: t('list.empty') }}
        columns={[
          {
            title: t('list.runOn'),
            dataIndex: 'runOn',
            render: (d: string, r) => (
              <Link to="/payroll/jobs/$reportId" params={{ reportId: r.id }}>
                {formatDate(d)}
              </Link>
            ),
          },
          {
            title: t('list.trigger'),
            dataIndex: 'triggerType',
            render: (v: JobReport['triggerType']) => <TriggerLabel trigger={v} />,
          },
          {
            title: t('list.outcome'),
            dataIndex: 'outcome',
            render: (v: JobReport['outcome']) => <OutcomeTag outcome={v} />,
          },
          { title: t('list.incidents'), dataIndex: 'incidentCount', align: 'right' },
          { title: t('list.finishedAt'), dataIndex: 'finishedAt', render: (v: string) => formatDateTime(v) },
          {
            title: '',
            key: 'open',
            render: (_: unknown, r) => (
              <Link to="/payroll/jobs/$reportId" params={{ reportId: r.id }}>
                {t('list.open')}
              </Link>
            ),
          },
        ]}
      />
    </div>
  );
}
