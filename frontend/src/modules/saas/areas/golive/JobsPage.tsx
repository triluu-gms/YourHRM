import { useState } from 'react';
import { Alert, Button, Input, Progress, Select, Space, Tag, Tooltip, Typography } from 'antd';
import { CloseCircleOutlined, ReloadOutlined, RedoOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { JOB_STATES, progressPercent, valueText, type JobFilter, type TenantJob } from './opsApi';
import { useJobAction, useTenantJobs } from './queries';
import { GOLIVE_NS } from './i18n';

const STATE_COLOURS: Record<string, string> = {
  READY: 'blue',
  RUNNING: 'processing',
  DONE: 'green',
  FAILED: 'red',
  DEAD: 'red',
  PAUSED: 'orange',
  CANCELLED: 'default',
};

/** US-SAAS-071: the tenant's background jobs with their progress; retry and cancel where the job type allows it. */
export function JobsPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const [filter, setFilter] = useState<JobFilter>({ limit: 100 });
  const [jobType, setJobType] = useState('');
  const q = useTenantJobs(filter);
  const action = useJobAction();
  const fb = useFeedback();
  const run = async (id: UUID, a: 'retry' | 'cancel') => {
    try {
      await action.mutateAsync({ id, action: a });
      fb.done(a === 'retry' ? t('jobs.retried') : t('jobs.cancelled'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const tenantState = q.data?.tenantState;
  return (
    <div>
      <PageHeader
        title={t('jobs.title')}
        subTitle={t('jobs.subTitle')}
        extra={
          <Button icon={<ReloadOutlined />} onClick={() => void q.refetch()} loading={q.isFetching}>
            {t('jobs.refresh')}
          </Button>
        }
      />
      {tenantState && tenantState !== 'ACTIVE' ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('jobs.tenantState', { state: tenantState })} /> : null}
      <Space wrap style={{ marginBottom: 12 }}>
        <Select<string>
          aria-label={t('jobs.state')}
          placeholder={t('jobs.state')}
          allowClear
          style={{ width: 180 }}
          value={filter.state}
          onChange={(v) => setFilter((f) => ({ ...f, state: v ?? undefined }))}
          options={JOB_STATES.map((s) => ({ value: s, label: t(`jobState.${s}`) }))}
        />
        <Input.Search
          aria-label={t('jobs.jobType')}
          placeholder={t('jobs.jobType')}
          allowClear
          style={{ width: 240 }}
          value={jobType}
          onChange={(e) => setJobType(e.target.value)}
          onSearch={(v) => setFilter((f) => ({ ...f, jobType: v.trim() || undefined }))}
        />
      </Space>
      <DataTable<TenantJob>
        data={q.data?.jobs ?? []}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        locale={{ emptyText: t('jobs.empty') }}
        columns={[
          {
            title: t('jobs.jobType'),
            dataIndex: 'jobType',
            render: (jt: string, j) => (
              <Space direction="vertical" size={0}>
                <span>{t(`jobType.${jt.replace(/\./g, '_')}`, { defaultValue: jt })}</span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {j.queue}
                </Typography.Text>
              </Space>
            ),
          },
          {
            title: t('jobs.state'),
            dataIndex: 'state',
            render: (s: string, j) => (
              <Space size={4} wrap>
                <Tag color={STATE_COLOURS[s] ?? 'default'}>{t(`jobState.${s}`, { defaultValue: s })}</Tag>
                {j.pausedByTenantState ? <Tag color="orange">{t('jobs.pausedByTenant')}</Tag> : null}
              </Space>
            ),
          },
          {
            title: t('jobs.progress'),
            dataIndex: 'progress',
            width: 200,
            render: (p: unknown, j) => {
              const pct = progressPercent(p);
              if (pct !== null) return <Progress percent={Math.round(pct)} size="small" status={j.state === 'FAILED' || j.state === 'DEAD' ? 'exception' : undefined} />;
              return p ? <Typography.Text type="secondary" style={{ fontSize: 12 }}>{valueText(p)}</Typography.Text> : null;
            },
          },
          { title: t('jobs.attempts'), dataIndex: 'attempts', align: 'right' },
          {
            title: t('jobs.lastError'),
            dataIndex: 'lastError',
            ellipsis: true,
            render: (e?: string | null) => (e ? <Tooltip title={e}><Typography.Text type="danger">{e}</Typography.Text></Tooltip> : null),
          },
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: (d: string) => formatDateTime(d) },
          { title: t('jobs.finishedAt'), dataIndex: 'finishedAt', render: (d?: string | null) => formatDateTime(d) },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_: unknown, j) =>
              j.retryable || j.cancellable ? (
                <PermissionGate anyOf={P.JOB_UPDATE}>
                  <Space size={4}>
                    {j.retryable ? (
                      <Button size="small" icon={<RedoOutlined />} onClick={() => void run(j.id, 'retry')}>
                        {t('jobs.retry')}
                      </Button>
                    ) : null}
                    {j.cancellable ? (
                      <ConfirmButton size="small" danger icon={<CloseCircleOutlined />} title={t('jobs.cancelConfirm')} onConfirm={() => run(j.id, 'cancel')}>
                        {t('jobs.cancel')}
                      </ConfirmButton>
                    ) : null}
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
