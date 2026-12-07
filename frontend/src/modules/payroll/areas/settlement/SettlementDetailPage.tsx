import { useState } from 'react';
import { useQuery } from '@tanstack/react-query';
import { Alert, Button, Card, Space, Tag, Typography } from 'antd';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { http, type UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useEmployeeLabel, useFeedback } from '@/shared/components';
import { formatDate, localizedName } from '@/shared/format';
import { LegalEntityName } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { CreateRunDrawer, ReasonModal } from '../runs/forms';
import { settlementApi, type SettlementItem } from './api';
import { useSettlement, useSettlementMutation } from './queries';
import { money, SettlementStatusTag } from './components';
import { ItemsDrawer, SeveranceDrawer, StatementModal } from './forms';
import { SETTLEMENT_NS } from './i18n';

const EDITABLE = ['OPEN', 'CALCULATED'];

interface NamedCode {
  code: string;
  nameVi?: string | null;
  nameEn?: string | null;
}

/** People's separation reason catalogue (`GET /people/separations/reasons`), for the names of the reason codes. */
function useSeparationReasons(legalEntityId: UUID | undefined) {
  return useQuery({
    queryKey: ['payroll', 'separation-reasons', legalEntityId],
    queryFn: () => http.get<{ grounds: NamedCode[]; subReasons: NamedCode[] }>('/people/separations/reasons', { params: { legalEntityId } }),
    enabled: !!legalEntityId,
    staleTime: 10 * 60_000,
  });
}

/** One final settlement: dates and deadline, computed and manual items, severance, statement and its FINAL_SETTLEMENT run. */
export function SettlementDetailPage({ settlementId }: { settlementId: UUID }) {
  const { t: tc } = useTranslation();
  const { t } = useTranslation(SETTLEMENT_NS);
  const fb = useFeedback();
  const navigate = useNavigate();
  const q = useSettlement(settlementId);
  const s = q.data;
  const reasons = useSeparationReasons(s?.legalEntityId);
  const { i18n } = useTranslation();
  const reasonName = (code: string) => {
    const r = reasons.data?.subReasons.find((x) => x.code === code) ?? reasons.data?.grounds.find((x) => x.code === code);
    return (r && localizedName(r, i18n.language)) || t(`separationType.${code}`, { defaultValue: code });
  };
  const employeeLabel = useEmployeeLabel(s?.employmentId, !!s && !s.employeeNo);
  const canUpdate = usePermission(P.SETTLEMENT_UPDATE);
  const canRun = usePermission(P.RUN_UPDATE);
  const cancel = useSettlementMutation((reason: string) => settlementApi.cancel(settlementId, reason));
  const [drawer, setDrawer] = useState<'items' | 'severance' | 'statement' | 'cancel' | 'run' | null>(null);

  if (q.error) return <ProblemAlert error={q.error} />;
  if (!s) return null;
  const editable = EDITABLE.includes(s.status);

  return (
    <div>
      <PageHeader
        title={t('detailTitle', { no: s.employeeNo ?? employeeLabel ?? '…' })}
        breadcrumb={[{ label: t('title'), to: '/payroll/final-settlements' }]}
        extra={
          <Space wrap>
            {canUpdate && editable ? <Button onClick={() => setDrawer('severance')}>{t('severance.button')}</Button> : null}
            {canUpdate ? <Button onClick={() => setDrawer('statement')}>{t('statement.button')}</Button> : null}
            {s.runId ? (
              <Link to="/payroll/runs/$runId" params={{ runId: s.runId }}>
                <Button type="primary">{t('run.open')}</Button>
              </Link>
            ) : canRun && editable ? (
              <Button type="primary" onClick={() => setDrawer('run')}>
                {t('run.create')}
              </Button>
            ) : null}
            {canUpdate && s.status === 'OPEN' ? (
              <Button danger onClick={() => setDrawer('cancel')}>
                {tc('action.cancel')}
              </Button>
            ) : null}
          </Space>
        }
      />
      {s.overdue ? <Alert type="error" showIcon style={{ marginBottom: 12 }} message={t('overdueHint', { date: s.deadlineDate ? formatDate(s.deadlineDate) : '' })} /> : null}
      <DescriptionList
        size="small"
        column={3}
        style={{ marginBottom: 16 }}
        items={[
          { label: tc('field.status'), value: <SettlementStatusTag status={s.status} /> },
          { label: t('field.legalEntity'), value: <LegalEntityName id={s.legalEntityId} /> },
          { label: t('field.terminationDate'), value: formatDate(s.terminationDate) },
          { label: t('field.lastWorkingDate'), value: s.lastWorkingDate ? formatDate(s.lastWorkingDate) : null, hideEmpty: true },
          { label: t('field.deadline'), value: s.deadlineDate ? formatDate(s.deadlineDate) : null, hideEmpty: true },
          { label: t('field.reasonCode'), value: s.reasonCode ? reasonName(s.reasonCode) : null, hideEmpty: true },
          { label: t('field.separationType'), value: s.separationType ? t(`separationType.${s.separationType}`, { defaultValue: s.separationType }) : null, hideEmpty: true },
          { label: t('field.initiatedBy'), value: s.initiatedBy ? t(`initiatedBy.${s.initiatedBy}`, { defaultValue: s.initiatedBy }) : null, hideEmpty: true },
          { label: t('field.noticeShortfallDays'), value: s.noticeShortfallDays, hideEmpty: true },
          { label: t('field.paidAt'), value: s.paidAt ? formatDate(s.paidAt) : null, hideEmpty: true },
          {
            label: t('statement.label'),
            value: s.statementDocumentId ? <Tag color="green">{t('statement.ready', { language: s.statementLanguage ?? '' })}</Tag> : null,
            hideEmpty: true,
          },
        ]}
      />
      <Card size="small" title={t('severance.title')} style={{ marginBottom: 16 }}>
        <DescriptionList
          size="small"
          column={3}
          items={[
            { label: t('field.severanceKind'), value: s.severanceKind ? t(`severanceKind.${s.severanceKind}`, { defaultValue: s.severanceKind }) : null },
            { label: t('field.serviceMonths'), value: s.serviceMonths },
            { label: t('field.paidServiceMonths'), value: s.paidServiceMonths },
            { label: t('field.uiMonthsExcluded'), value: s.uiMonthsExcluded },
            { label: t('field.severanceYears'), value: s.severanceYears },
            { label: t('field.severanceBasis'), value: money(s.severanceBasisAmount) },
            { label: t('field.severance'), value: <Typography.Text strong>{money(s.severanceAmount)}</Typography.Text> },
          ]}
        />
      </Card>
      <Card
        size="small"
        title={t('items.cardTitle')}
        extra={
          canUpdate && editable ? (
            <Button size="small" onClick={() => setDrawer('items')}>
              {t('items.edit')}
            </Button>
          ) : null
        }
      >
        <DataTable<SettlementItem>
          rowKey={(i) => `${i.code}-${i.source}-${i.note ?? ''}`}
          data={s.items}
          locale={{ emptyText: t('items.empty') }}
          columns={[
            { title: t('field.item'), dataIndex: 'code', render: (c: string) => t(`item.${c}`, { defaultValue: c }) },
            { title: t('field.kind'), dataIndex: 'kind', render: (k: string) => <Tag color={k === 'DEDUCTION' ? 'red' : 'green'}>{t(`kind.${k}`, { defaultValue: k })}</Tag> },
            { title: t('field.source'), dataIndex: 'source', render: (x: string) => t(`source.${x}`, { defaultValue: x }) },
            { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: money },
            { title: t('field.taxable'), dataIndex: 'taxable', align: 'right', render: money },
            { title: t('field.note'), dataIndex: 'note' },
          ]}
        />
      </Card>
      {cancel.error ? <ProblemAlert error={cancel.error} style={{ marginTop: 12 }} /> : null}
      {drawer === 'items' ? <ItemsDrawer settlement={s} onClose={() => setDrawer(null)} /> : null}
      {drawer === 'severance' ? <SeveranceDrawer settlement={s} onClose={() => setDrawer(null)} /> : null}
      {drawer === 'statement' ? <StatementModal settlement={s} onClose={() => setDrawer(null)} /> : null}
      {drawer === 'cancel' ? (
        <ReasonModal
          danger
          title={t('cancelTitle')}
          onSubmit={(reason) => cancel.mutateAsync(reason).then(() => fb.done(t('cancelled')))}
          onClose={() => setDrawer(null)}
        />
      ) : null}
      {drawer === 'run' ? (
        <CreateRunDrawer
          initial={{ finalSettlementId: s.id }}
          onClose={() => setDrawer(null)}
          onCreated={(run) => void navigate({ to: '/payroll/runs/$runId', params: { runId: run.id } })}
        />
      ) : null}
    </div>
  );
}
