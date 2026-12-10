import { useState } from 'react';
import { Link } from '@tanstack/react-router';
import { Alert, Badge, Button, Card, Col, Form, List, Row, Space, Tabs, Tag, Typography } from 'antd';
import { CheckCircleTwoTone, CloseCircleTwoTone, EditOutlined, ImportOutlined, LockOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import dayjs from 'dayjs';
import { PermissionGate } from '@/shared/auth';
import { DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { monthLabel, pick, type Dashboard, type PlanView, type StepView } from './api';
import { useDashboard, useUpdatePlan } from './queries';
import { BlockersTable } from './BlockersTable';
import { Amount, AreaStatus, LegalEntityName } from './components';
import { PlanFields, type PlanForm } from './GoLivePlansPage';
import { ColumnMappingTab } from './ColumnMappingTab';
import { ControlTotalsTab } from './ControlTotalsTab';
import { ReconciliationTab } from './ReconciliationTab';
import { AdjustmentsTab } from './AdjustmentsTab';
import { ComparisonTab } from './ComparisonTab';
import { GOLIVE_NS } from './i18n';

export const PLAN_TABS = ['overview', 'columns', 'totals', 'reconciliation', 'adjustments', 'comparison'] as const;
export type PlanTab = (typeof PLAN_TABS)[number];

/**
 * The go-live dashboard of one legal entity (US-SAAS-060..070): the cut-over plan, load steps, blockers and checklist,
 * then one tab per activity: unknown-column mapping, control totals, reconciliation with its two-person sign-off,
 * adjustment batches after the lock, and the legacy payroll comparison.
 */
export function GoLivePlanPage({ planId, initialTab }: { planId: UUID; initialTab?: PlanTab }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useDashboard(planId);
  const [editing, setEditing] = useState(false);
  const d = q.data;
  const back = [{ label: t('plans.title'), to: '/saas/go-live' }];
  if (q.error) {
    return (
      <div>
        <PageHeader title={t('plan.title')} breadcrumb={back} />
        <ProblemAlert error={q.error} />
      </div>
    );
  }
  if (!d) return <DataTable data={[]} isLoading />;
  const plan = d.plan;
  const open = plan.status !== 'LOCKED';
  const unmapped = d.blockers.filter((b) => b.code === 'UNMAPPED_COLUMNS').length;
  return (
    <div>
      <PageHeader
        breadcrumb={back}
        title={
          <Space>
            {t('plan.title')}: <LegalEntityName id={plan.legalEntityId} fallback={plan.legalEntityCode} />
            <AreaStatus group="planStatus" status={plan.status} />
          </Space>
        }
        subTitle={t('plan.subTitle', { month: monthLabel(plan.goLiveMonth), date: formatDate(plan.cutoffDate) })}
        extra={
          <>
            <Link to="/core/imports">
              <Button icon={<ImportOutlined />}>{t('plans.importCentre')}</Button>
            </Link>
            {open ? (
              <PermissionGate anyOf={P.GOLIVE_UPDATE}>
                <Button icon={<EditOutlined />} onClick={() => setEditing(true)}>
                  {t('plan.edit')}
                </Button>
              </PermissionGate>
            ) : null}
          </>
        }
      />
      <LockAlert plan={plan} />
      <Tabs
        defaultActiveKey={initialTab ?? 'overview'}
        destroyOnHidden
        items={[
          { key: 'overview', label: t('plan.tabOverview'), children: <OverviewTab dashboard={d} /> },
          {
            key: 'columns',
            label: (
              <Badge count={unmapped} size="small" offset={[8, 0]}>
                {t('plan.tabColumns')}
              </Badge>
            ),
            children: <ColumnMappingTab dashboard={d} />,
          },
          { key: 'totals', label: t('plan.tabTotals'), children: <ControlTotalsTab plan={plan} /> },
          { key: 'reconciliation', label: t('plan.tabReconciliation'), children: <ReconciliationTab plan={plan} /> },
          { key: 'adjustments', label: t('plan.tabAdjustments'), children: <AdjustmentsTab plan={plan} /> },
          { key: 'comparison', label: t('plan.tabComparison'), children: <ComparisonTab plan={plan} /> },
        ]}
      />
      {editing ? <EditPlanDrawer plan={plan} onClose={() => setEditing(false)} /> : null}
    </div>
  );
}

/** US-SAAS-067: the first approved regular run locks the opening balances. */
function LockAlert({ plan }: { plan: PlanView }) {
  const { t } = useTranslation(GOLIVE_NS);
  if (plan.status === 'LOCKED') {
    return (
      <Alert
        type="info"
        showIcon
        icon={<LockOutlined />}
        style={{ marginBottom: 12 }}
        message={t('plan.locked', { at: formatDateTime(plan.lockedAt), run: plan.lockedByRunNo ?? '', month: monthLabel(plan.lockedPeriodMonth) })}
        description={t('plan.lockedHint')}
      />
    );
  }
  return (
    <Alert
      type={plan.signedOff ? 'success' : 'warning'}
      showIcon
      style={{ marginBottom: 12 }}
      message={plan.signedOff ? t('plan.openSigned') : t('plan.openNotSigned')}
    />
  );
}

function OverviewTab({ dashboard: d }: { dashboard: Dashboard }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const plan = d.plan;
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Row gutter={[16, 16]}>
        <Col xs={24} lg={14}>
          <Card size="small" title={t('plan.cutover')}>
            <DescriptionList
              column={1}
              size="small"
              items={[
                { label: t('field.goLiveMonth'), value: monthLabel(plan.goLiveMonth) },
                { label: t('field.cutoffDate'), value: formatDate(plan.cutoffDate) },
                { label: t('field.taxYearStart'), value: formatDate(plan.taxYearStart) },
                { label: t('field.taxYear'), value: plan.taxYear },
                {
                  label: t('field.skippedSteps'),
                  value: plan.skippedSteps.length ? plan.skippedSteps.map((s) => <Tag key={s}>{t(`step.${s}`, { defaultValue: s })}</Tag>) : null,
                },
                { label: t('field.comparisonTolerance'), value: <Amount value={plan.comparisonTolerance} /> },
                { label: t('field.note'), value: plan.note, hideEmpty: true },
                { label: t('field.lockedAt'), value: plan.lockedAt ? formatDateTime(plan.lockedAt) : null, hideEmpty: true },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} lg={10}>
          <Card size="small" title={t('plan.checklist')}>
            <List
              size="small"
              dataSource={d.checklist}
              renderItem={(c) => (
                <List.Item>
                  <Space>
                    {c.done ? <CheckCircleTwoTone twoToneColor="#52c41a" /> : <CloseCircleTwoTone twoToneColor="#bfbfbf" />}
                    <span>{pick(i18n.language, c.labelVi, c.labelEn)}</span>
                  </Space>
                </List.Item>
              )}
            />
          </Card>
        </Col>
      </Row>
      <Card size="small" title={t('plan.steps')}>
        <StepsTable steps={d.steps} />
      </Card>
      <Card
        size="small"
        title={
          <Space>
            {t('plan.blockers')}
            <Badge count={d.blockers.length} showZero color={d.blockers.length ? 'red' : 'green'} />
          </Space>
        }
      >
        <BlockersTable blockers={d.blockers} />
      </Card>
    </Space>
  );
}

function StepsTable({ steps }: { steps: StepView[] }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  return (
    <DataTable<StepView>
      rowKey="step"
      data={steps}
      size="small"
      columns={[
        { title: '#', dataIndex: 'stepNo', width: 48 },
        {
          title: t('field.step'),
          dataIndex: 'nameVi',
          render: (_: string, s) => (
            <Space size={4} wrap>
              {pick(i18n.language, s.nameVi, s.nameEn)}
              {s.required ? <Tag color="blue">{t('plan.required')}</Tag> : null}
            </Space>
          ),
        },
        { title: t('field.status'), dataIndex: 'status', render: (s: string) => <AreaStatus group="stepStatus" status={s} /> },
        {
          title: t('field.mayLoad'),
          dataIndex: 'mayLoad',
          render: (m: boolean) => (m ? <Tag color="green">{t('plan.mayLoad')}</Tag> : <Tag>{t('plan.waiting')}</Tag>),
        },
        {
          title: t('field.loads'),
          dataIndex: 'importTypes',
          render: (_: unknown, s) => (
            <Space direction="vertical" size={2}>
              {s.importTypes.map((it) => (
                <Space key={it.importType} size={4}>
                  <code>{it.importType}</code>
                  {!it.registered ? (
                    <Tag>{t('catalogue.notRegistered')}</Tag>
                  ) : it.latestJob ? (
                    <Link to="/core/imports/$jobId" params={{ jobId: it.latestJob.jobId }}>
                      <AreaStatus group="jobStatus" status={it.latestJob.status} />
                    </Link>
                  ) : s.mayLoad ? (
                    <Link to="/core/imports" search={{ type: it.importType }}>
                      {t('catalogue.load')}
                    </Link>
                  ) : (
                    <AreaStatus group="jobStatus" status="NONE" />
                  )}
                </Space>
              ))}
            </Space>
          ),
        },
      ]}
    />
  );
}

function EditPlanDrawer({ plan, onClose }: { plan: PlanView; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<PlanForm>();
  const update = useUpdatePlan(plan.id);
  const fb = useFeedback();
  const submit = async () => {
    let v: PlanForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await update.mutateAsync({
        goLiveMonth: v.goLiveMonth?.startOf('month').format('YYYY-MM-DD'),
        skippedSteps: v.skippedSteps ?? [],
        comparisonTolerance: v.comparisonTolerance ?? 0,
        note: v.note?.trim() ?? '',
      });
      fb.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer
      open
      title={t('plan.editTitle')}
      onClose={onClose}
      onSubmit={() => void submit()}
      submitting={update.isPending}
      error={update.error}
      footerExtra={<Typography.Text type="secondary">{t('plan.editHint')}</Typography.Text>}
    >
      <PlanFields
        form={form}
        initial={{
          legalEntityId: plan.legalEntityId,
          goLiveMonth: dayjs(plan.goLiveMonth),
          skippedSteps: plan.skippedSteps,
          comparisonTolerance: Number(plan.comparisonTolerance),
          note: plan.note ?? '',
        }}
      />
    </FormDrawer>
  );
}
