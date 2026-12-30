import { useState } from 'react';
import { Button, Select, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { PAY_NS, PayGroupPicker, usePayGroupsLookup } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { RUN_STATUSES, RUN_TYPES, type Run } from './api';
import { useRuns } from './queries';
import { CreateRunDrawer } from './forms';
import { ScopedRunButton } from '../run-control/ScopedRunButton';
import { money, RunStatusTag, RunTypeLabel } from './components';
import { RUNS_NS } from './i18n';

const month = (iso: string) => `${iso.slice(5, 7)}/${iso.slice(0, 4)}`;

/** Payroll runs (BR-PAY-011, US-PAY-030): filter by pay group / status / type, create a run. */
export function RunsPage() {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const navigate = useNavigate();
  const groups = usePayGroupsLookup();
  const [payGroupId, setPayGroupId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [runType, setRunType] = useState<string | undefined>();
  const [creating, setCreating] = useState(false);
  const list = useRuns({ payGroupId, status, runType });
  const groupCode = (id: UUID) => groups.data?.find((g) => g.id === id)?.code ?? '';
  const rows = [...(list.data ?? [])].sort((a, b) => b.periodMonth.localeCompare(a.periodMonth) || b.runNo.localeCompare(a.runNo));

  return (
    <div>
      <PageHeader
        title={tr('title')}
        subTitle={tr('subTitle')}
        extra={
          <Space>
            {/* Dev2 pay-p2: subset / single / simulation run (BR-PAY-073) */}
            <ScopedRunButton onCreated={(run) => void navigate({ to: '/payroll/runs/$runId', params: { runId: run.id } })} />
            <PermissionGate anyOf={P.RUN_UPDATE}>
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
                {tr('create.button')}
              </Button>
            </PermissionGate>
          </Space>
        }
      >
        <Space wrap>
          <PayGroupPicker aria-label={tp('period.payGroup')} placeholder={tp('period.payGroup')} style={{ width: 240 }} value={payGroupId} onChange={setPayGroupId} />
          <Select
            aria-label={t('field.status')}
            placeholder={t('field.status')}
            allowClear
            style={{ width: 170 }}
            value={status}
            onChange={setStatus}
            options={RUN_STATUSES.map((s) => ({ value: s, label: tp(`runStatus.${s}`) }))}
          />
          <Select
            aria-label={tr('field.runType')}
            placeholder={tr('field.runType')}
            allowClear
            style={{ width: 190 }}
            value={runType}
            onChange={setRunType}
            options={RUN_TYPES.map((r) => ({ value: r, label: tp(`runType.${r}`) }))}
          />
        </Space>
      </PageHeader>
      <DataTable<Run>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tr('empty') }}
        columns={[
          {
            title: tr('field.runNo'),
            dataIndex: 'runNo',
            render: (no: string, r) => (
              <Link to="/payroll/runs/$runId" params={{ runId: r.id }}>
                <code>{no}</code>
              </Link>
            ),
          },
          { title: tp('period.payGroup'), dataIndex: 'payGroupId', render: (id: UUID) => <code>{groupCode(id)}</code> },
          { title: tr('field.month'), dataIndex: 'periodMonth', render: month },
          { title: tr('field.runType'), key: 'type', render: (_, r) => <RunTypeLabel runType={r.runType} subtypeCode={r.subtypeCode} /> },
          { title: tr('totals.headcount'), key: 'hc', align: 'right', render: (_, r) => r.totals?.headcount ?? null },
          { title: tr('totals.gross'), key: 'gross', align: 'right', render: (_, r) => money(r.totals?.gross) },
          { title: tr('totals.net'), key: 'net', align: 'right', render: (_, r) => money(r.totals?.net) },
          { title: tr('field.paymentDate'), dataIndex: 'paymentDate', render: (d?: string | null) => (d ? formatDate(d) : null) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <RunStatusTag status={s} /> },
        ]}
      />
      {creating ? (
        <CreateRunDrawer
          initial={{ payGroupId }}
          onClose={() => setCreating(false)}
          onCreated={(run) => void navigate({ to: '/payroll/runs/$runId', params: { runId: run.id } })}
        />
      ) : null}
    </div>
  );
}
