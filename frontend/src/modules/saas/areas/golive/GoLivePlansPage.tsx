import { useState } from 'react';
import { Link, useNavigate } from '@tanstack/react-router';
import { Button, Checkbox, DatePicker, Form, Input, InputNumber, Space, Tabs, Tag, Tooltip, Typography, type FormInstance } from 'antd';
import { CheckCircleTwoTone, DownloadOutlined, ImportOutlined, LockOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDate } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { goliveApi, monthLabel, pick, SKIPPABLE_STEPS, type PlanView, type TemplateView } from './api';
import { useCatalogue, useCreatePlan, usePlans } from './queries';
import { AreaStatus, LegalEntityName, LegalEntitySelect } from './components';
import { GOLIVE_NS } from './i18n';

/**
 * Go-live programme (EP-SAAS-09): the cut-over plan of each legal entity (US-SAAS-060) and the template catalogue in
 * load order with the status of each load (US-SAAS-059). The uploads go through Core's import centre.
 */
export function GoLivePlansPage({ initialTab }: { initialTab?: 'plans' | 'catalogue' }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [creating, setCreating] = useState(false);
  return (
    <div>
      <PageHeader
        title={t('plans.title')}
        subTitle={t('plans.subTitle')}
        extra={
          <>
            <Link to="/core/imports">
              <Button icon={<ImportOutlined />}>{t('plans.importCentre')}</Button>
            </Link>
            <PermissionGate anyOf={P.GOLIVE_UPDATE}>
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
                {t('plans.create')}
              </Button>
            </PermissionGate>
          </>
        }
      />
      <Tabs
        defaultActiveKey={initialTab ?? 'plans'}
        destroyOnHidden
        items={[
          { key: 'plans', label: t('plans.tabPlans'), children: <PlansTable /> },
          { key: 'catalogue', label: t('plans.tabCatalogue'), children: <CatalogueTab /> },
        ]}
      />
      {creating ? <CreatePlanDrawer onClose={() => setCreating(false)} /> : null}
    </div>
  );
}

function PlansTable() {
  const { t } = useTranslation(GOLIVE_NS);
  const q = usePlans();
  return (
    <DataTable<PlanView>
      data={q.data ?? []}
      isLoading={q.isLoading}
      error={q.error}
      locale={{ emptyText: t('plans.empty') }}
      columns={[
        {
          title: t('field.legalEntity'),
          dataIndex: 'legalEntityId',
          render: (id: UUID, p) => (
            <Link to="/saas/go-live/$planId" params={{ planId: p.id }}>
              <LegalEntityName id={id} fallback={p.legalEntityCode} />
            </Link>
          ),
        },
        { title: t('field.goLiveMonth'), dataIndex: 'goLiveMonth', render: (m: string) => monthLabel(m) },
        { title: t('field.cutoffDate'), dataIndex: 'cutoffDate', render: (d: string) => formatDate(d) },
        { title: t('field.taxYear'), dataIndex: 'taxYear' },
        {
          title: t('field.status'),
          dataIndex: 'status',
          render: (s: string, p) => (
            <Space size={4}>
              <AreaStatus group="planStatus" status={s} />
              {p.signedOff ? <Tag icon={<CheckCircleTwoTone twoToneColor="#52c41a" />}>{t('plans.signedOff')}</Tag> : null}
            </Space>
          ),
        },
        {
          title: t('field.lockedBy'),
          dataIndex: 'lockedByRunNo',
          render: (no: string | null, p) =>
            no ? (
              <Space size={4}>
                <LockOutlined />
                {t('plans.lockedBy', { run: no, month: monthLabel(p.lockedPeriodMonth) })}
              </Space>
            ) : null,
        },
      ]}
    />
  );
}

function CatalogueTab() {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const q = useCatalogue(legalEntityId);
  const fb = useFeedback();
  const lang = i18n.language.startsWith('en') ? 'en' : 'vi';
  const rows = [...(q.data ?? [])].sort((a, b) => (a.stepNo || 99) - (b.stepNo || 99));
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Space wrap>
        <LegalEntitySelect
          aria-label={t('field.legalEntity')}
          placeholder={t('catalogue.pickEntity')}
          style={{ width: 300 }}
          value={legalEntityId}
          onChange={(v) => setLegalEntityId(v ?? undefined)}
        />
        <Typography.Text type="secondary">{t('catalogue.hint')}</Typography.Text>
      </Space>
      <DataTable<TemplateView>
        rowKey="importType"
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        columns={[
          {
            title: t('field.step'),
            dataIndex: 'stepNo',
            render: (n: number, r) => (
              <span>
                {n > 0 ? `${n}. ` : ''}
                {pick(i18n.language, r.stepNameVi, r.stepNameEn)}
              </span>
            ),
          },
          {
            title: t('field.template'),
            dataIndex: 'importType',
            render: (code: string, r) => (
              <Space direction="vertical" size={0}>
                <span>
                  {pick(i18n.language, r.nameVi, r.nameEn) || code} {r.anchor ? <Tag>{t('catalogue.anchor')}</Tag> : null}
                </span>
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {code}
                  {r.templateVersion ? ` · v${r.templateVersion}` : ''}
                  {r.ownerModule ? ` · ${t(`module.${r.ownerModule}`, { defaultValue: r.ownerModule })}` : ''}
                </Typography.Text>
              </Space>
            ),
          },
          {
            title: t('field.dependsOn'),
            dataIndex: 'dependsOn',
            render: (d: string[]) => (d.length ? d.join(', ') : null),
          },
          {
            title: t('field.loadStatus'),
            key: 'latest',
            render: (_: unknown, r) =>
              !r.registered ? (
                <Tooltip title={t('catalogue.notRegisteredHint')}>
                  <Tag>{t('catalogue.notRegistered')}</Tag>
                </Tooltip>
              ) : !legalEntityId ? null : r.latestJob ? (
                <Link to="/core/imports/$jobId" params={{ jobId: r.latestJob.jobId }}>
                  <AreaStatus group="jobStatus" status={r.latestJob.status} />
                </Link>
              ) : (
                <AreaStatus group="jobStatus" status="NONE" />
              ),
          },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_: unknown, r) =>
              r.registered ? (
                <Space size={4}>
                  <Button
                    size="small"
                    icon={<DownloadOutlined />}
                    onClick={() => goliveApi.downloadTemplate(r.importType, lang).catch(fb.failed)}
                  >
                    {t('catalogue.template')}
                  </Button>
                  <Link to="/core/imports" search={{ type: r.importType }}>
                    <Button size="small" icon={<ImportOutlined />}>
                      {t('catalogue.load')}
                    </Button>
                  </Link>
                </Space>
              ) : null,
          },
        ]}
      />
    </Space>
  );
}

interface PlanForm {
  legalEntityId?: UUID;
  goLiveMonth?: Dayjs;
  skippedSteps?: string[];
  comparisonTolerance?: number | null;
  note?: string;
}

function CreatePlanDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<PlanForm>();
  const create = useCreatePlan();
  const fb = useFeedback();
  const navigate = useNavigate();
  const submit = async () => {
    let v: PlanForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const plan = await create.mutateAsync({
        legalEntityId: v.legalEntityId,
        goLiveMonth: v.goLiveMonth?.startOf('month').format('YYYY-MM-DD'),
        skippedSteps: v.skippedSteps ?? [],
        comparisonTolerance: v.comparisonTolerance ?? null,
        note: v.note?.trim() || null,
      });
      fb.created();
      onClose();
      void navigate({ to: '/saas/go-live/$planId', params: { planId: plan.id } });
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open title={t('plans.createTitle')} onClose={onClose} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <PlanFields form={form} />
    </FormDrawer>
  );
}

/** The fields of a cut-over plan; the legal entity is fixed once the plan exists. */
export function PlanFields({ form, initial }: { form: FormInstance<PlanForm>; initial?: PlanForm }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const month = Form.useWatch('goLiveMonth', form);
  return (
    <Form form={form} layout="vertical" initialValues={initial ?? { skippedSteps: [], comparisonTolerance: 0 }}>
      <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true, message: t('plans.entityRequired') }]}>
        <LegalEntitySelect disabled={!!initial} />
      </Form.Item>
      <Form.Item
        name="goLiveMonth"
        label={t('field.goLiveMonth')}
        rules={[{ required: true, message: t('plans.monthRequired') }]}
        extra={month ? t('plans.cutoffHint', { date: formatDate(month.startOf('month').subtract(1, 'day').format('YYYY-MM-DD')) }) : t('plans.monthHint')}
      >
        <DatePicker picker="month" format="MM/YYYY" style={{ width: '100%' }} />
      </Form.Item>
      <Form.Item name="skippedSteps" label={t('field.skippedSteps')} extra={t('plans.skippedHint')}>
        <Checkbox.Group
          options={SKIPPABLE_STEPS.map((s) => ({ value: s, label: t(`step.${s}`, { defaultValue: s }) }))}
          style={{ display: 'flex', flexDirection: 'column', gap: 4 }}
        />
      </Form.Item>
      <Form.Item name="comparisonTolerance" label={t('field.comparisonTolerance')} extra={t('plans.toleranceHint')}>
        <InputNumber min={0} step={1000} style={{ width: '100%' }} addonAfter="VND" lang={i18n.language} />
      </Form.Item>
      <Form.Item name="note" label={t('field.note')}>
        <Input.TextArea rows={3} maxLength={2000} />
      </Form.Item>
    </Form>
  );
}

export type { PlanForm };
