import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Space, Tabs, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney, formatNumber } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import type { Figures, PlanActual, PlanLine, PlanWarning, StaffingPlan } from './api';
import { OrgUnitSelect, RecStatus, useOrgUnitName } from './components';
import { useAddLine, useConfirmRemap, useDeleteLine, usePlan, usePlanActuals, usePrefill, useRevisePlan, useSubmitPlan } from './queries';
import { PLANNING_NS } from './i18n';

const EDITABLE = ['DRAFT', 'RETURNED'];

/** One staffing plan version: header, lines (cost masked without `rec.plan.cost_view`), submit / revise, R-01. */
export function PlanDetailPage({ planId }: { planId: UUID }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const query = usePlan(planId);
  const submit = useSubmitPlan(planId);
  const prefill = usePrefill(planId);
  const revise = useRevisePlan(planId);
  const [adding, setAdding] = useState(false);
  const [reason, setReason] = useState('');
  const plan = query.data;
  if (query.error) return <ProblemAlert error={query.error} />;
  if (!plan) return null;
  const editable = EDITABLE.includes(plan.status);
  return (
    <div>
      <PageHeader
        breadcrumb={[{ label: t('plan.title'), to: '/recruitment/staffing-plans' }, { label: plan.planCode }]}
        title={`${plan.planCode} · ${plan.name}`}
        subTitle={<RecStatus status={plan.status} />}
        extra={
          <PermissionGate anyOf={P.PLAN_UPDATE}>
            {editable ? (
              <>
                <Button onClick={() => prefill.mutateAsync().then((r) => fb.done(t('plan.prefilled', { created: r.linesCreated, updated: r.linesUpdated })), fb.failed)}>
                  {t('plan.prefill')}
                </Button>
                <Button icon={<PlusOutlined />} onClick={() => setAdding(true)}>
                  {t('plan.addLine')}
                </Button>
                <ConfirmButton type="primary" onConfirm={() => submit.mutateAsync().then(() => fb.done(), fb.failed)}>
                  {t('plan.submit')}
                </ConfirmButton>
              </>
            ) : plan.status === 'APPROVED' ? (
              <Space.Compact>
                <Input aria-label={t('plan.reviseReason')} placeholder={t('plan.reviseReason')} value={reason} onChange={(e) => setReason(e.target.value)} />
                <Button disabled={!reason.trim()} onClick={() => revise.mutateAsync(reason.trim()).then(() => fb.done(), fb.failed)}>
                  {t('plan.revise')}
                </Button>
              </Space.Compact>
            ) : null}
          </PermissionGate>
        }
      />
      <OnCostWarning plan={plan} />
      <DescriptionList
        items={[
          { label: t('common.period'), value: `${formatDate(plan.periodStart)} – ${formatDate(plan.periodEnd)}` },
          { label: t('plan.version'), value: plan.planVersion },
          { label: t('plan.totalHc'), value: plan.totalPlannedHc },
          { label: t('plan.totalFte'), value: formatNumber(plan.totalPlannedFte) },
          { label: t('plan.totalCost'), value: plan.costVisible ? formatMoney(plan.totalCostPeriod, plan.currencyCode) : t('common.noCost') },
          { label: t('plan.reviseReason'), value: plan.changeReason, hideEmpty: true },
        ]}
      />
      <Tabs
        style={{ marginTop: 16 }}
        items={[
          { key: 'lines', label: t('plan.lines'), children: <Lines plan={plan} editable={editable} /> },
          { key: 'actuals', label: t('plan.actuals'), children: <Actuals planId={plan.id} /> },
        ]}
      />
      {adding ? <AddLineDrawer plan={plan} onClose={() => setAdding(false)} /> : null}
    </div>
  );
}

function onCostWarning(plan: StaffingPlan): PlanWarning | undefined {
  return plan.warnings?.find((w) => w.code === 'on-cost-rate-zero');
}

function formatPercent(v: number | null | undefined): string {
  return v == null ? '—' : `${formatNumber(Math.round(v * 10000) / 100)}%`;
}

/** D-rec-dev1-04: the employer on-cost rate is 0, so the budget is understated. */
function OnCostWarning({ plan }: { plan: StaffingPlan }) {
  const { t } = useTranslation(PLANNING_NS);
  const w = onCostWarning(plan);
  if (!w) return null;
  const text = [w.settingZero ? t('plan.onCostZeroSetting') : null, w.lineIds.length > 0 ? t('plan.onCostZeroLines', { n: w.lineIds.length }) : null]
    .filter(Boolean)
    .join(' ');
  return <Alert type="warning" showIcon role="alert" message={t('plan.onCostZero')} description={text} style={{ marginBottom: 12 }} />;
}

function Lines({ plan, editable }: { plan: StaffingPlan; editable: boolean }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const unitName = useOrgUnitName();
  const remove = useDeleteLine(plan.id);
  const remap = useConfirmRemap(plan.id);
  const zeroOnCost = new Set(onCostWarning(plan)?.lineIds ?? []);
  return (
    <DataTable<PlanLine>
      data={plan.lines}
      columns={[
        { title: t('common.orgUnit'), key: 'unit', render: (_, r) => unitName(r.orgUnitId) },
        { title: t('common.position'), key: 'pos', render: (_, r) => r.proposedPositionRef ?? r.positionId?.slice(0, 8) ?? '—' },
        { title: t('plan.actualHcAtStart'), dataIndex: 'actualHcAtStart', align: 'right' },
        { title: t('plan.plannedHc'), dataIndex: 'plannedHc', align: 'right' },
        { title: t('plan.plannedFte'), dataIndex: 'plannedFte', align: 'right', render: (v: number) => formatNumber(v) },
        { title: t('plan.plannedHires'), dataIndex: 'plannedHires', align: 'right' },
        { title: t('plan.plannedExits'), dataIndex: 'plannedExits', align: 'right' },
        {
          title: t('plan.onCostRate'),
          key: 'onCost',
          align: 'right',
          render: (_, r) =>
            zeroOnCost.has(r.id) ? (
              <Tag color="warning">{formatPercent(0)}</Tag>
            ) : (
              formatPercent(r.onCostRate)
            ),
        },
        ...(plan.costVisible
          ? [
              { title: t('plan.costMonth'), key: 'cm', align: 'right' as const, render: (_: unknown, r: PlanLine) => formatMoney(r.budgetCostMonth, plan.currencyCode) },
              { title: t('plan.costPeriod'), key: 'cp', align: 'right' as const, render: (_: unknown, r: PlanLine) => formatMoney(r.budgetCostPeriod, plan.currencyCode) },
            ]
          : []),
        {
          title: '',
          key: 'actions',
          render: (_, r) => (
            <PermissionGate anyOf={P.PLAN_UPDATE}>
              <Space>
                {r.remapStatus && r.remapStatus !== 'OK' && r.remapStatus !== 'REMAPPED' ? (
                  <>
                    <Tag color="orange">{t('plan.remap')}</Tag>
                    {r.remapStatus === 'ORG_UNIT_MOVED' ? (
                      <Button size="small" onClick={() => remap.mutateAsync(r.id).then(() => fb.done(), fb.failed)}>
                        {t('plan.confirmRemap')}
                      </Button>
                    ) : null}
                  </>
                ) : null}
                {editable ? (
                  <ConfirmButton size="small" danger onConfirm={() => remove.mutateAsync(r.id).then(() => fb.deleted(), fb.failed)}>
                    ✕
                  </ConfirmButton>
                ) : null}
              </Space>
            </PermissionGate>
          ),
        },
      ]}
    />
  );
}

interface LineValues {
  orgUnitId: UUID;
  positionId?: string;
  proposedPositionRef?: string;
  plannedHc: number;
  plannedHires?: number;
  plannedExits?: number;
  budgetCostMonth?: number;
}

function AddLineDrawer({ plan, onClose }: { plan: StaffingPlan; onClose: () => void }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<LineValues>();
  const add = useAddLine(plan.id);
  const submit = async () => {
    let v: LineValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await add.mutateAsync({
        orgUnitId: v.orgUnitId,
        positionId: v.positionId?.trim() || null,
        proposedPositionRef: v.proposedPositionRef?.trim() || null,
        plannedHc: v.plannedHc,
        plannedHires: v.plannedHires ?? null,
        plannedExits: v.plannedExits ?? null,
        budgetCostMonth: v.budgetCostMonth ?? null,
      });
      fb.created();
      onClose();
    } catch {
      // shown by the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('plan.addLine')} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form<LineValues> form={form} layout="vertical" initialValues={{ plannedHc: 1 }}>
        <Form.Item name="orgUnitId" label={t('common.orgUnit')} rules={[{ required: true }]}>
          <OrgUnitSelect legalEntityId={plan.legalEntityId} />
        </Form.Item>
        <Form.Item name="positionId" label={t('common.positionId')}>
          <Input />
        </Form.Item>
        <Form.Item name="proposedPositionRef" label={t('common.proposedPosition')}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="plannedHc" label={t('plan.plannedHc')} rules={[{ required: true }]}>
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item name="plannedHires" label={t('plan.plannedHires')}>
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item name="plannedExits" label={t('plan.plannedExits')}>
            <InputNumber min={0} />
          </Form.Item>
        </Space>
        {plan.costVisible ? (
          <Form.Item name="budgetCostMonth" label={t('plan.costMonth')}>
            <MoneyInput style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

/** R-01 for this plan version. */
export function Actuals({ planId, data }: { planId?: UUID; data?: PlanActual }) {
  const query = usePlanActuals(planId ?? '', !!planId && !data);
  const actual = data ?? query.data;
  if (query.error) return <ProblemAlert error={query.error} />;
  if (!actual) return null;
  return <ActualsTable actual={actual} />;
}

export function ActualsTable({ actual }: { actual: PlanActual }) {
  const { t } = useTranslation(PLANNING_NS);
  const unitName = useOrgUnitName();
  const figureColumns = [
    { title: t('plan.budgetHc'), key: 'b', align: 'right' as const, render: (_: unknown, r: { figures: Figures }) => r.figures.budgetHc },
    { title: t('plan.actualHc'), key: 'a', align: 'right' as const, render: (_: unknown, r: { figures: Figures }) => r.figures.actualHc },
    { title: t('common.openVacancies'), key: 'o', align: 'right' as const, render: (_: unknown, r: { figures: Figures }) => r.figures.openVacancies },
    { title: t('plan.pendingApproval'), key: 'p', align: 'right' as const, render: (_: unknown, r: { figures: Figures }) => r.figures.pendingApproval },
    { title: t('plan.acceptedNotStarted'), key: 'n', align: 'right' as const, render: (_: unknown, r: { figures: Figures }) => r.figures.acceptedNotStarted },
    { title: t('plan.variance'), key: 'v', align: 'right' as const, render: (_: unknown, r: { figures: Figures }) => r.figures.variance },
  ];
  return (
    <div>
      {!actual.actualsAvailable ? <Alert type="info" showIcon message={t('plan.noActuals')} style={{ marginBottom: 12 }} /> : null}
      <DataTable
        rowKey="orgUnitId"
        data={actual.orgUnits}
        columns={[{ title: t('common.orgUnit'), key: 'u', render: (_: unknown, r: PlanActual['orgUnits'][number]) => r.orgUnitName ?? unitName(r.orgUnitId) }, ...figureColumns]}
        summary={() => (
          <tr>
            <td>
              <b>{t('plan.totalHc')}</b>
            </td>
            <td style={{ textAlign: 'right' }}>{actual.total.budgetHc}</td>
            <td style={{ textAlign: 'right' }}>{actual.total.actualHc}</td>
            <td style={{ textAlign: 'right' }}>{actual.total.openVacancies}</td>
            <td style={{ textAlign: 'right' }}>{actual.total.pendingApproval}</td>
            <td style={{ textAlign: 'right' }}>{actual.total.acceptedNotStarted}</td>
            <td style={{ textAlign: 'right' }}>{actual.total.variance}</td>
          </tr>
        )}
      />
    </div>
  );
}
