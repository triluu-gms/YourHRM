import { useMemo, useState } from 'react';
import { Button, Card, Input, InputNumber, Select, Space, Tag, Typography } from 'antd';
import { ReloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import type { DeadJob, QueueCount } from '../api';
import { useDeadJobs, useJobSummary, useResolveJob } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleRoles, ReasonModal, useConsoleFeedback, useTarget } from '../common';

const STATE_COLOURS: Record<string, string> = { READY: 'blue', RUNNING: 'processing', DONE: 'green', FAILED: 'orange', DEAD: 'red' };

/**
 * Job queue health (BR-SAAS-090, US-SAAS-071 operator side, PLATFORM_OPS): jobs by queue, type and state with the
 * oldest one, then the DEAD jobs, each replayed or discarded with a reason.
 */
export function JobsPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const summary = useJobSummary();
  const [queue, setQueue] = useState<string | undefined>();
  const [tenantId, setTenantId] = useState('');
  const [limit, setLimit] = useState<number>(100);
  const dead = useDeadJobs({ queue, tenantId: tenantId.trim() || undefined, limit });
  const resolve = useResolveJob();
  const feedback = useConsoleFeedback();
  const action = useTarget<{ kind: 'replay' | 'discard'; job: DeadJob }>();
  const queues = useMemo(() => Array.from(new Set((summary.data ?? []).map((s) => s.queue))).sort(), [summary.data]);

  const submit = async (reason: string) => {
    if (!action.target) return;
    const { kind, job } = action.target;
    try {
      await resolve.mutateAsync({ action: kind, tenantId: job.tenantId, jobId: job.id, reason });
      feedback.done(kind === 'replay' ? t('jobs.replayed') : t('jobs.discarded'));
      action.close();
    } catch {
      // shown in the modal
    }
  };

  return (
    <div>
      <PageHeader
        title={t('jobs.title')}
        subTitle={t('jobs.subTitle')}
        extra={
          <Button
            icon={<ReloadOutlined />}
            onClick={() => {
              void summary.refetch();
              void dead.refetch();
            }}
          >
            {t('action.refresh')}
          </Button>
        }
      />
      <Card size="small" title={t('jobs.summary')} style={{ marginBottom: 16 }}>
        <DataTable<QueueCount>
          rowKey={(r) => `${r.queue}/${r.jobType}/${r.state}`}
          data={summary.data}
          isLoading={summary.isLoading}
          error={summary.error}
          columns={[
            { title: t('jobs.queue'), dataIndex: 'queue' },
            { title: t('jobs.type'), dataIndex: 'jobType', render: (v: string) => <Typography.Text code>{v}</Typography.Text> },
            { title: t('field.state'), dataIndex: 'state', render: (s: string) => <Tag color={STATE_COLOURS[s] ?? 'default'}>{t(`jobState.${s}`, { defaultValue: s })}</Tag> },
            { title: t('jobs.count'), dataIndex: 'jobs', align: 'right' },
            { title: t('jobs.oldest'), dataIndex: 'oldest', render: (d?: string | null) => formatDateTime(d) },
          ]}
        />
      </Card>
      <Card size="small" title={t('jobs.dead')}>
        <Space wrap style={{ marginBottom: 12 }}>
          <Select
            allowClear
            aria-label={t('jobs.queue')}
            placeholder={t('jobs.queue')}
            style={{ width: 200 }}
            value={queue}
            onChange={setQueue}
            options={queues.map((q) => ({ value: q, label: q }))}
          />
          <Input
            allowClear
            aria-label={t('jobs.tenantId')}
            placeholder={t('jobs.tenantId')}
            style={{ width: 340 }}
            value={tenantId}
            onChange={(e) => setTenantId(e.target.value)}
          />
          <InputNumber aria-label={t('jobs.limit')} min={1} max={1000} value={limit} onChange={(v) => setLimit(v ?? 100)} />
        </Space>
        <DataTable<DeadJob>
          data={dead.data}
          isLoading={dead.isLoading}
          error={dead.error}
          columns={[
            { title: t('jobs.queue'), dataIndex: 'queue' },
            { title: t('jobs.type'), dataIndex: 'jobType', render: (v: string) => <Typography.Text code>{v}</Typography.Text> },
            { title: t('jobs.tenantId'), dataIndex: 'tenantId', render: (v: string) => <Typography.Text copyable={{ text: v }}>{v.slice(0, 8)}…</Typography.Text> },
            { title: t('jobs.attempts'), dataIndex: 'attempts', align: 'right' },
            {
              title: t('jobs.lastError'),
              dataIndex: 'lastError',
              render: (e?: string | null) => (
                <Typography.Paragraph ellipsis={{ rows: 2, expandable: true }} style={{ marginBottom: 0, maxWidth: 420 }}>
                  {e ?? '—'}
                </Typography.Paragraph>
              ),
            },
            { title: t('jobs.finishedAt'), dataIndex: 'finishedAt', render: (d?: string | null) => formatDateTime(d) },
            {
              key: 'actions',
              render: (_: unknown, job) => (
                <PlatformRoleGate anyOf={ConsoleRoles.OPS}>
                  <Space>
                    <Button size="small" type="primary" onClick={() => action.open({ kind: 'replay', job })}>
                      {t('jobs.replay')}
                    </Button>
                    <Button size="small" danger onClick={() => action.open({ kind: 'discard', job })}>
                      {t('jobs.discard')}
                    </Button>
                  </Space>
                </PlatformRoleGate>
              ),
            },
          ]}
        />
      </Card>
      <ReasonModal
        open={!!action.target}
        title={action.target ? t(action.target.kind === 'replay' ? 'jobs.replayTitle' : 'jobs.discardTitle', { type: action.target.job.jobType }) : ''}
        danger={action.target?.kind === 'discard'}
        onCancel={() => {
          action.close();
          resolve.reset();
        }}
        onSubmit={(r) => void submit(r)}
        submitting={resolve.isPending}
        error={resolve.error}
      />
    </div>
  );
}
