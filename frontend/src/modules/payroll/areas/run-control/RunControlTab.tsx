import { useState } from 'react';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { PayrollPermissions as P } from '../../permissions';
import type { Run } from '../runs/api';
import { ReasonModal } from '../runs/forms';
import type { CloseFinding, Reversal } from './api';
import { useClosePreview, useRequestReversal, useReversals, useRunScope, useWithdrawReversal } from './queries';
import { RUN_CONTROL_NS } from './i18n';

const REVERSAL_COLOURS: Record<string, string> = { PENDING: 'gold', APPLIED: 'green', REJECTED: 'red', WITHDRAWN: 'default', FAILED: 'red' };
const OUTCOME_TYPES = { PASSED: 'success', WARNED: 'warning', BLOCKED: 'error' } as const;

/** Dev2 pay-p2 tab of a run: its scope and mode (BR-PAY-073), reversal (BR-PAY-079) and close check (BR-PAY-080). */
export function RunControlTab({ run }: { run: Run }) {
  return (
    <Space direction="vertical" style={{ width: '100%' }} size="middle">
      <ScopeCard run={run} />
      <ReversalCard run={run} />
      {run.status === 'PAID' ? <CloseCard run={run} /> : null}
    </Space>
  );
}

function ScopeCard({ run }: { run: Run }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const scope = useRunScope(run.id);
  const s = scope.data;
  return (
    <Card size="small" title={t('scope.title')} loading={scope.isLoading}>
      {s ? (
        <Space direction="vertical">
          <Space>
            <Tag color={s.mode === 'SIMULATION' ? 'purple' : 'blue'}>{t(`scope.mode.${s.mode}`)}</Tag>
            <Tag>{t(`scope.kind.${s.scopeKind}`)}</Tag>
            {s.note ? <Typography.Text type="secondary">{s.note}</Typography.Text> : null}
          </Space>
          {s.mode === 'SIMULATION' ? <Alert type="info" showIcon message={t('scope.simulationHint')} /> : null}
        </Space>
      ) : null}
    </Card>
  );
}

function ReversalCard({ run }: { run: Run }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const fb = useFeedback();
  const list = useReversals(run.id);
  const request = useRequestReversal(run.id);
  const withdraw = useWithdrawReversal(run.id);
  const [asking, setAsking] = useState(false);
  const rows = list.data ?? [];
  const open = rows.some((r) => r.status === 'PENDING' || r.status === 'APPLIED');
  const reversible = ['PAID', 'CLOSED'].includes(run.status) && run.subtypeCode !== 'REVERSAL' && !open;
  return (
    <Card
      size="small"
      title={t('reversal.title')}
      extra={
        reversible ? (
          <PermissionGate anyOf={P.RUN_REVERSE}>
            <Button danger onClick={() => setAsking(true)}>
              {t('reversal.request')}
            </Button>
          </PermissionGate>
        ) : null
      }
    >
      <DataTable<Reversal>
        rowKey="id"
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('reversal.empty') }}
        columns={[
          { title: t('reversal.field.reason'), dataIndex: 'reason' },
          { title: t('reversal.field.requestedAt'), dataIndex: 'requestedAt', render: (d: string) => formatDateTime(d) },
          {
            title: t('reversal.field.status'),
            dataIndex: 'status',
            render: (s: string) => <Tag color={REVERSAL_COLOURS[s] ?? 'default'}>{t(`reversal.status.${s}`)}</Tag>,
          },
          { title: t('reversal.field.decidedAt'), dataIndex: 'decidedAt', render: (d?: string | null) => (d ? formatDateTime(d) : null) },
          { title: t('reversal.field.failure'), dataIndex: 'failure' },
          {
            title: '',
            key: 'actions',
            render: (_, r) =>
              r.reversalRunId ? (
                <Link to="/payroll/runs/$runId" params={{ runId: r.reversalRunId }}>
                  {t('reversal.openRun')}
                </Link>
              ) : r.status === 'PENDING' ? (
                <PermissionGate anyOf={P.RUN_REVERSE}>
                  <Button
                    size="small"
                    loading={withdraw.isPending}
                    onClick={() => void withdraw.mutateAsync(r.id).then(() => fb.done(t('reversal.withdrawn')), fb.failed)}
                  >
                    {t('reversal.withdraw')}
                  </Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {asking ? (
        <ReasonModal
          title={t('reversal.request')}
          description={t('reversal.requestHint')}
          danger
          onSubmit={(reason) => request.mutateAsync(reason).then(() => fb.done(t('reversal.requested')))}
          onClose={() => setAsking(false)}
        />
      ) : null}
    </Card>
  );
}

function CloseCard({ run }: { run: Run }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const preview = useClosePreview(run.id, true);
  const o = preview.data;
  return (
    <Card size="small" title={t('close.title')} loading={preview.isLoading}>
      {o ? (
        o.findings.length === 0 ? (
          <Alert type="success" showIcon message={t('close.noRules')} />
        ) : (
          <>
            <Alert type={OUTCOME_TYPES[o.outcome]} showIcon message={t(`close.outcome.${o.outcome}`)} style={{ marginBottom: 12 }} />
            <DataTable<CloseFinding>
              rowKey="code"
              data={o.findings}
              columns={[
                { title: t('close.title'), dataIndex: 'code', render: (c: string) => t(`close.rule.${c}`, { defaultValue: c }) },
                { title: t('close.level'), dataIndex: 'level', render: (l: string) => t(`close.levelName.${l}`) },
                { title: t('close.maxCount'), key: 'count', render: (_, f) => `${f.count} / ${f.maxCount}` },
                { title: '', dataIndex: 'fired', render: (fired: boolean) => (fired ? <Tag color="red">{t('close.fired')}</Tag> : <Tag color="green">{t('close.ok')}</Tag>) },
              ]}
            />
          </>
        )
      ) : null}
    </Card>
  );
}
