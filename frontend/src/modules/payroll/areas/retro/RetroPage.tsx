import { useState } from 'react';
import { Alert, Button, DatePicker, Select, Space, Tabs, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, EmployeeName, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatMoney, ISO_DATE } from '@/shared/format';
import { LegalEntityName, LegalEntitySelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { ReasonModal } from '../runs/forms';
import { RETRO_STATUSES, type DetectResult, type RetroCase, type RetroItem } from './api';
import { useCancelRetro, useDetectRetro, useRetroCases, useRetroReport } from './queries';
import { RETRO_NS } from './i18n';

const month = (iso?: string | null) => (iso ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : null);
const money = (v?: number | null) => (v == null ? null : formatMoney(v));
const COLOURS: Record<string, string> = { DETECTED: 'gold', INCLUDED: 'blue', PAID: 'green', CANCELLED: 'default' };

/** Retro pay (BR-PAY retro, US-PAY-085): detected cases waiting for the next REGULAR / FINAL_SETTLEMENT run, and the deltas paid. */
export function RetroPage() {
  const { t } = useTranslation(RETRO_NS);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  return (
    <div>
      <PageHeader title={t('title')} subTitle={t('subTitle')}>
        <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.allLegalEntities')} style={{ width: 280 }} value={legalEntityId} onChange={setLegalEntityId} />
      </PageHeader>
      <Tabs
        items={[
          { key: 'cases', label: t('cases.tab'), children: <CasesTab legalEntityId={legalEntityId} /> },
          { key: 'report', label: t('report.tab'), children: <ReportTab legalEntityId={legalEntityId} /> },
        ]}
      />
    </div>
  );
}

function CasesTab({ legalEntityId }: { legalEntityId?: UUID }) {
  const { t } = useTranslation(RETRO_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const [status, setStatus] = useState<string | undefined>('DETECTED');
  const list = useRetroCases({ legalEntityId, status });
  const detect = useDetectRetro();
  const [result, setResult] = useState<DetectResult | null>(null);
  const [cancelling, setCancelling] = useState<RetroCase | null>(null);
  const rows = [...(list.data ?? [])].sort((a, b) => b.detectedAt.localeCompare(a.detectedAt));

  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          aria-label={tc('field.status')}
          placeholder={tc('field.status')}
          allowClear
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={RETRO_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
        <PermissionGate anyOf={P.RUN_UPDATE}>
          <Button
            type="primary"
            loading={detect.isPending}
            onClick={() =>
              void detect.mutateAsync(legalEntityId).then((r) => {
                setResult(r);
                fb.done(t('cases.detected', { count: r.detected }));
              }, () => undefined)
            }
          >
            {t('cases.detect')}
          </Button>
        </PermissionGate>
      </Space>
      {detect.error ? <ProblemAlert error={detect.error} style={{ marginBottom: 12 }} /> : null}
      {result ? <Alert type="info" showIcon closable onClose={() => setResult(null)} style={{ marginBottom: 12 }} message={t('cases.detected', { count: result.detected })} /> : null}
      <DataTable<RetroCase>
        rowKey="id"
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('cases.empty') }}
        columns={[
          { title: t('field.employment'), dataIndex: 'employmentId', render: (id?: UUID | null) => <EmployeeName id={id} /> },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          { title: t('field.originMonth'), dataIndex: 'originPeriodMonth', render: month },
          { title: t('field.causes'), dataIndex: 'causes', render: (cs: string[]) => cs.map((c) => <Tag key={c}>{t(`cause.${c}`, { defaultValue: c })}</Tag>) },
          { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <Tag color={COLOURS[s] ?? 'default'}>{t(`status.${s}`, { defaultValue: s })}</Tag> },
          {
            title: t('field.targetRun'),
            dataIndex: 'targetRunId',
            render: (id?: UUID | null) =>
              id ? (
                <Link to="/payroll/runs/$runId" params={{ runId: id }}>
                  {t('field.openRun')}
                </Link>
              ) : null,
          },
          { title: t('field.detectedAt'), dataIndex: 'detectedAt', render: (d: string) => formatDateTime(d) },
          { title: t('field.note'), dataIndex: 'note' },
          {
            title: '',
            key: 'actions',
            render: (_, c) =>
              c.status === 'DETECTED' ? (
                <PermissionGate anyOf={P.RUN_UPDATE}>
                  <Button size="small" danger onClick={() => setCancelling(c)}>
                    {tc('action.cancel')}
                  </Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {cancelling ? <CancelCase retroCase={cancelling} onClose={() => setCancelling(null)} /> : null}
    </>
  );
}

function CancelCase({ retroCase, onClose }: { retroCase: RetroCase; onClose: () => void }) {
  const { t } = useTranslation(RETRO_NS);
  const fb = useFeedback();
  const cancel = useCancelRetro(retroCase.id);
  return (
    <ReasonModal
      danger
      title={t('cases.cancelTitle', { month: month(retroCase.originPeriodMonth) })}
      description={t('cases.cancelHint')}
      onSubmit={(reason) => cancel.mutateAsync(reason).then(() => fb.done(t('cases.cancelled')))}
      onClose={onClose}
    />
  );
}

function ReportTab({ legalEntityId }: { legalEntityId?: UUID }) {
  const { t } = useTranslation(RETRO_NS);
  const { t: tc } = useTranslation();
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().startOf('year'), dayjs().startOf('month')]);
  const q = useRetroReport(
    { legalEntityId, fromMonth: range[0].startOf('month').format(ISO_DATE), toMonth: range[1].startOf('month').format(ISO_DATE) },
    true,
  );
  const items = q.data ?? [];
  const total = items.reduce((s, i) => s + (i.delta ?? 0), 0);
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <DatePicker.RangePicker picker="month" format="MM/YYYY" allowClear={false} aria-label={t('report.months')} value={range} onChange={(v) => v && v[0] && v[1] && setRange([v[0], v[1]])} />
      </Space>
      <DataTable<RetroItem>
        rowKey="id"
        data={items}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('report.empty') }}
        title={() => (items.length > 0 ? t('report.total', { amount: formatMoney(total) }) : null)}
        columns={[
          { title: t('field.employment'), dataIndex: 'employmentId', render: (id?: UUID | null) => <EmployeeName id={id} /> },
          { title: t('field.originMonth'), dataIndex: 'originMonth', render: month },
          { title: t('field.component'), dataIndex: 'componentCode', render: (c: string) => <code>{c}</code> },
          { title: t('field.original'), dataIndex: 'original', align: 'right', render: money },
          { title: t('field.recalculated'), dataIndex: 'recalculated', align: 'right', render: money },
          { title: t('field.delta'), dataIndex: 'delta', align: 'right', render: money },
          { title: t('field.taxableDelta'), dataIndex: 'taxableDelta', align: 'right', render: money },
          { title: t('field.causes'), dataIndex: 'cause', render: (c?: string | null) => (c ? <Tag>{t(`cause.${c}`, { defaultValue: c })}</Tag> : null) },
          { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <Tag color={COLOURS[s] ?? 'default'}>{t(`status.${s}`, { defaultValue: s })}</Tag> },
          {
            title: t('field.targetRun'),
            dataIndex: 'targetRunId',
            render: (id?: UUID | null) =>
              id ? (
                <Link to="/payroll/runs/$runId" params={{ runId: id }}>
                  {t('field.openRun')}
                </Link>
              ) : null,
          },
        ]}
      />
    </>
  );
}
