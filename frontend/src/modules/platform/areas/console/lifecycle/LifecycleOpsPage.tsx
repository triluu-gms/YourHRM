import { useState } from 'react';
import { Button, Card, Select, Space, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { ReasonModal, useConsoleFeedback } from '../common';
import type { PurgeRun, Sandbox, TenantExport } from './api';
import { useAllExports, useAllPurgeRuns, useAllSandboxes, useEndSandbox, useRunLifecycleJobs } from './queries';
import { EXPORT_COLOURS, PURGE_COLOURS } from './DataLifecycleTab';
import { ExportCoverageCard } from './ExportCoverageCard';

const STATUSES = ['REQUESTED', 'RUNNING', 'READY', 'FAILED', 'EXPIRED'] as const;
const SANDBOX_COLOURS: Record<string, string> = { REQUESTED: 'default', PROVISIONING: 'blue', READY: 'green', FAILED: 'red', EXPIRED: 'default' };

const copiedRows = (s: Sandbox) => {
  try {
    return Object.values(JSON.parse(s.copied ?? '{}') as Record<string, number>).reduce((a, b) => a + b, 0);
  } catch {
    return 0;
  }
};

/** BR-SAAS-018: whether a finished export left encrypted / pii:P3 columns out. */
export function ExportCompleteness({ value }: { value: TenantExport }) {
  const { t } = useTranslation(CONSOLE_NS);
  if (value.complete == null) return <>—</>;
  // SAAS-P2C-01/02: columns excluded by design are named in the tooltip, never counted as missing
  const excluded = (value.excludedColumns ?? []).map((x) => `${x.column} (${x.reason})`).join(', ');
  return value.complete ? (
    <Tag color="green" title={excluded ? t('lifecycle.excludedCount', { count: value.excludedColumns?.length ?? 0 }) + ': ' + excluded : undefined}>
      {t('lifecycle.complete')}
    </Tag>
  ) : (
    <Tag color="orange" title={(value.omittedColumns ?? []).join(', ')}>
      {t('lifecycle.incomplete', { count: value.omittedColumns?.length ?? 0 })}
    </Tag>
  );
}

/**
 * Data lifecycle across tenants (PLATFORM_OPS): every full export (open ones first to watch the 72-hour due date,
 * NFR-SAAS-019), every purge run and every tenant sandbox (BR-SAAS-031, ended early with a reason); one pass of the
 * lifecycle jobs on demand.
 */
export function LifecycleOpsPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const [status, setStatus] = useState<string | undefined>();
  const exports = useAllExports(status);
  const runs = useAllPurgeRuns();
  const jobs = useRunLifecycleJobs();
  const sandboxes = useAllSandboxes();
  const endSandbox = useEndSandbox();
  const [ending, setEnding] = useState<Sandbox | null>(null);
  const doEnd = async (reason: string) => {
    if (!ending) return;
    try {
      await endSandbox.mutateAsync({ tenantId: ending.tenantId, id: ending.id, reason });
      feedback.done(t('lifecycle.sandboxEnded'));
      setEnding(null);
    } catch {
      // shown in the modal
    }
  };
  const runNow = async () => {
    try {
      const r = await jobs.mutateAsync();
      feedback.done(t('lifecycle.jobsDone', { summary: Object.entries(r).map(([k, v]) => `${k}: ${v}`).join(', ') }));
    } catch (e) {
      feedback.failed(e);
    }
  };
  const tenantLink = (id: string) => (
    <Link to="/platform/tenants/$tenantId" params={{ tenantId: id }} search={{ tab: 'lifecycle' }}>
      {id.slice(-12)}
    </Link>
  );
  return (
    <div>
      <PageHeader
        title={t('lifecycle.opsTitle')}
        subTitle={t('lifecycle.opsSubTitle')}
        extra={
          <Button onClick={() => void runNow()} loading={jobs.isPending}>
            {t('lifecycle.runJobs')}
          </Button>
        }
      />
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <Card size="small" title={t('lifecycle.exports')} extra={<Select allowClear aria-label={t('lifecycle.status')} placeholder={t('lifecycle.status')} style={{ width: 180 }} value={status} onChange={setStatus} options={STATUSES.map((s) => ({ value: s, label: t(`lifecycle.exportStatus.${s}`) }))} />}>
          <DataTable<TenantExport>
            data={exports.data}
            isLoading={exports.isLoading}
            error={exports.error}
            columns={[
              { title: t('lifecycle.tenant'), dataIndex: 'tenantId', render: tenantLink },
              { title: t('lifecycle.trigger'), dataIndex: 'triggerType', render: (v: string) => t(`lifecycle.triggerType.${v}`, { defaultValue: v }) },
              { title: t('lifecycle.status'), dataIndex: 'status', render: (s: string) => <Tag color={EXPORT_COLOURS[s] ?? 'default'}>{t(`lifecycle.exportStatus.${s}`, { defaultValue: s })}</Tag> },
              { title: t('lifecycle.requestedAt'), dataIndex: 'requestedAt', render: (v: string) => formatDateTime(v) },
              { title: t('lifecycle.dueAt'), dataIndex: 'dueAt', render: (v: string) => formatDateTime(v) },
              { title: t('lifecycle.rows'), dataIndex: 'rowCount', render: (v?: number | null) => formatNumber(v) },
              { title: t('lifecycle.attempts'), dataIndex: 'attempts' },
              { title: t('lifecycle.completeness'), key: 'complete', render: (_, e) => <ExportCompleteness value={e} /> },
            ]}
          />
        </Card>
        <ExportCoverageCard />
        <Card size="small" title={t('lifecycle.purgeRuns')}>
          <DataTable<PurgeRun>
            data={runs.data}
            isLoading={runs.isLoading}
            error={runs.error}
            columns={[
              { title: t('lifecycle.tenant'), dataIndex: 'tenantId', render: tenantLink },
              { title: t('lifecycle.status'), dataIndex: 'status', render: (s: string) => <Tag color={PURGE_COLOURS[s] ?? 'default'}>{t(`lifecycle.purgeStatus.${s}`, { defaultValue: s })}</Tag> },
              { title: t('lifecycle.plannedAt'), dataIndex: 'plannedAt', render: (v: string) => formatDateTime(v) },
              { title: t('lifecycle.deletedRows'), dataIndex: 'totalDeleted', render: (n: number) => formatNumber(n) },
              { title: t('lifecycle.finishedAt'), dataIndex: 'finishedAt', render: (v?: string | null) => formatDateTime(v) },
            ]}
          />
        </Card>
        <Card size="small" title={t('lifecycle.sandboxes')}>
          <DataTable<Sandbox>
            data={sandboxes.data}
            isLoading={sandboxes.isLoading}
            error={sandboxes.error}
            columns={[
              { title: t('lifecycle.tenant'), dataIndex: 'tenantId', render: tenantLink },
              { title: t('lifecycle.sandboxSlug'), dataIndex: 'sandboxSlug', render: (v?: string | null) => v ?? '—' },
              { title: t('lifecycle.status'), dataIndex: 'status', render: (s: string) => <Tag color={SANDBOX_COLOURS[s] ?? 'default'}>{t(`lifecycle.sandboxStatus.${s}`, { defaultValue: s })}</Tag> },
              { title: t('lifecycle.masked'), dataIndex: 'maskPii', render: (m: boolean) => (m ? t('lifecycle.yes') : <Tag color="orange">{t('lifecycle.no')}</Tag>) },
              { title: t('lifecycle.requestedAt'), dataIndex: 'requestedAt', render: (v: string) => formatDateTime(v) },
              { title: t('lifecycle.copiedRows'), key: 'rows', render: (_, s) => formatNumber(copiedRows(s)) },
              { title: t('lifecycle.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => formatDateTime(v) },
              {
                key: 'actions',
                render: (_, s) =>
                  s.status === 'READY' ? (
                    <Button size="small" danger onClick={() => setEnding(s)}>
                      {t('lifecycle.endSandbox')}
                    </Button>
                  ) : null,
              },
            ]}
          />
        </Card>
      </Space>
      <ReasonModal
        key={ending?.id ?? 'none'}
        open={!!ending}
        danger
        title={t('lifecycle.endSandboxTitle', { slug: ending?.sandboxSlug ?? '' })}
        okText={t('lifecycle.endSandbox')}
        onCancel={() => setEnding(null)}
        onSubmit={(reason) => void doEnd(reason)}
        submitting={endSandbox.isPending}
        error={endSandbox.error}
      >
        {t('lifecycle.endSandboxHint')}
      </ReasonModal>
    </div>
  );
}
