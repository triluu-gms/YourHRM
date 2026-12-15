import { useState } from 'react';
import { Button, Drawer, Space, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { usePeriod } from '../privacy/components';
import { PRIVACY_NS } from '../privacy/i18n';
import type { RetentionRun, RetentionRunItem } from './api';
import { useRetentionRun, useRetentionRuns, useStartRetentionRun } from './queries';
import { LIFECYCLE_NS } from './i18n';

const RUN_COLOURS: Record<string, string> = { RUNNING: 'blue', COMPLETED: 'green', FAILED: 'red' };
const OUTCOME_COLOURS: Record<string, string> = { DRY_RUN: 'default', APPLIED: 'green', APPLY_DISABLED: 'default', NO_HANDLER: 'gold', HELD: 'purple', FAILED: 'red' };

/**
 * The retention job of the tenant (BR-SAAS-082): runs (scheduled nightly, or started by the DPO) with counts per data
 * category. A dry run only counts; applying deletes / anonymises what is past retention, never below the legal floor
 * and never data on hold (refused with `retention-apply-disabled` until the platform enables it).
 */
export function RetentionRunsPage() {
  const { t } = useTranslation(LIFECYCLE_NS);
  const feedback = useFeedback();
  const q = useRetentionRuns();
  const start = useStartRetentionRun();
  const [open, setOpen] = useState<string | null>(null);
  const run = async (dryRun: boolean) => {
    try {
      const v = await start.mutateAsync(dryRun);
      feedback.done(t(dryRun ? 'retention.startedDry' : 'retention.startedApply'));
      setOpen(v.run.id);
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <div>
      <PageHeader
        title={t('retention.title')}
        subTitle={t('retention.subTitle')}
        extra={
          <PermissionGate anyOf={P.RETENTION_RUN}>
            <Space>
              <Button type="primary" loading={start.isPending} onClick={() => void run(true)}>
                {t('retention.dryRun')}
              </Button>
              <ConfirmButton danger title={t('retention.applyConfirm')} loading={start.isPending} onConfirm={() => run(false)}>
                {t('retention.apply')}
              </ConfirmButton>
            </Space>
          </PermissionGate>
        }
      />
      <DataTable<RetentionRun>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('retention.startedAt'), dataIndex: 'startedAt', render: (v: string) => formatDateTime(v) },
          { title: t('retention.mode'), dataIndex: 'dryRun', render: (d: boolean) => <Tag color={d ? 'default' : 'orange'}>{t(d ? 'retention.modeDry' : 'retention.modeApply')}</Tag> },
          { title: t('retention.asOf'), dataIndex: 'asOf', render: (v: string) => formatDate(v) },
          { title: t('retention.status'), dataIndex: 'status', render: (s: string) => <Tag color={RUN_COLOURS[s] ?? 'default'}>{t(`runStatus.${s}`, { defaultValue: s })}</Tag> },
          { title: t('retention.eligible'), dataIndex: 'eligible', render: (n: number) => formatNumber(n) },
          { title: t('retention.applied'), dataIndex: 'applied', render: (n: number) => formatNumber(n) },
          { title: t('retention.held'), dataIndex: 'held', render: (n: number) => formatNumber(n) },
          {
            key: 'actions',
            render: (_, r) => (
              <Button size="small" onClick={() => setOpen(r.id)}>
                {t('retention.details')}
              </Button>
            ),
          },
        ]}
      />
      <RunDrawer id={open} onClose={() => setOpen(null)} />
    </div>
  );
}

function RunDrawer({ id, onClose }: { id: string | null; onClose: () => void }) {
  const { t } = useTranslation(LIFECYCLE_NS);
  const { t: tp } = useTranslation(PRIVACY_NS);
  const period = usePeriod();
  const q = useRetentionRun(id);
  const v = q.data;
  return (
    <Drawer open={!!id} width={900} onClose={onClose} destroyOnHidden title={v ? t('retention.detailTitle', { date: formatDate(v.run.asOf) }) : ''}>
      {v ? (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
          <DescriptionList
            column={3}
            items={[
              { label: t('retention.mode'), value: t(v.run.dryRun ? 'retention.modeDry' : 'retention.modeApply') },
              { label: t('retention.status'), value: t(`runStatus.${v.run.status}`, { defaultValue: v.run.status }) },
              { label: t('retention.startedAt'), value: formatDateTime(v.run.startedAt) },
              { label: t('retention.eligible'), value: formatNumber(v.run.eligible) },
              { label: t('retention.applied'), value: formatNumber(v.run.applied) },
              { label: t('retention.held'), value: formatNumber(v.run.held) },
            ]}
          />
          <DataTable<RetentionRunItem>
            data={v.items}
            columns={[
              { title: t('retention.category'), dataIndex: 'dataCategory', render: (c: string) => tp(`dataCategory.${c}`, { defaultValue: c }) },
              { title: t('retention.module'), dataIndex: 'module', render: (m?: string | null) => m ?? '—' },
              { title: t('retention.action'), dataIndex: 'action', render: (a: string) => tp(`retentionAction.${a}`, { defaultValue: a }) },
              { title: t('retention.period'), dataIndex: 'retentionPeriod', render: (p: string) => period(p) },
              { title: t('retention.cutoff'), dataIndex: 'cutoff', render: (d: string) => formatDate(d) },
              { title: t('retention.outcome'), dataIndex: 'outcome', render: (o: string) => <Tag color={OUTCOME_COLOURS[o] ?? 'default'}>{t(`outcome.${o}`, { defaultValue: o })}</Tag> },
              { title: t('retention.eligible'), dataIndex: 'eligible', render: (n: number) => formatNumber(n) },
              { title: t('retention.applied'), dataIndex: 'applied', render: (n: number) => formatNumber(n) },
              { title: t('retention.held'), dataIndex: 'held', render: (n: number) => formatNumber(n) },
              { title: t('retention.note'), dataIndex: 'detail', render: (d?: string | null) => d ?? '' },
            ]}
          />
        </Space>
      ) : null}
    </Drawer>
  );
}
