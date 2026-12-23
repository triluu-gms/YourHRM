import { useState } from 'react';
import { Button, DatePicker, Form, Input, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import type { StaffingPlan } from './api';
import { LegalEntitySelect, RecStatus } from './components';
import { useCreatePlan, usePlans } from './queries';
import { PLANNING_NS } from './i18n';

/** Staffing plans (BR-REC-001..006): list by legal entity, create a plan header. */
export function PlansPage() {
  const { t } = useTranslation(PLANNING_NS);
  const navigate = useNavigate();
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [creating, setCreating] = useState(false);
  const query = usePlans({ legalEntityId });
  return (
    <div>
      <PageHeader
        title={t('plan.title')}
        subTitle={t('plan.subtitle')}
        extra={
          <PermissionGate anyOf={P.PLAN_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('plan.create')}
            </Button>
          </PermissionGate>
        }
      />
      <Space style={{ marginBottom: 12 }}>
        <LegalEntitySelect allowClear aria-label={t('common.legalEntity')} placeholder={t('common.pickLegalEntity')} style={{ width: 320 }} value={legalEntityId} onChange={setLegalEntityId} />
      </Space>
      <DataTable<StaffingPlan>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: t('plan.empty') }}
        onRow={(row) => ({ style: { cursor: 'pointer' }, onClick: () => void navigate({ to: '/recruitment/staffing-plans/$planId', params: { planId: row.id } }) })}
        columns={[
          {
            title: t('plan.planCode'),
            dataIndex: 'planCode',
            render: (code: string, row) => (
              <Link to="/recruitment/staffing-plans/$planId" params={{ planId: row.id }} onClick={(e) => e.stopPropagation()}>
                {code}
              </Link>
            ),
          },
          { title: t('common.name'), dataIndex: 'name' },
          { title: t('common.period'), key: 'period', render: (_, r) => `${formatDate(r.periodStart)} – ${formatDate(r.periodEnd)}` },
          { title: t('plan.version'), dataIndex: 'planVersion' },
          { title: t('plan.totalHc'), dataIndex: 'totalPlannedHc', align: 'right' },
          {
            title: t('plan.totalCost'),
            key: 'cost',
            align: 'right',
            render: (_, r) => (r.costVisible ? formatMoney(r.totalCostPeriod, r.currencyCode) : '—'),
          },
          {
            title: t('common.status'),
            dataIndex: 'status',
            render: (s: string, r) => (
              <Space size={4}>
                <RecStatus status={s} />
                {r.warnings?.some((w) => w.code === 'on-cost-rate-zero') ? <Tag color="warning">{t('plan.onCostZero')}</Tag> : null}
              </Space>
            ),
          },
        ]}
      />
      {creating ? (
        <CreatePlanDrawer
          onClose={() => setCreating(false)}
          onSaved={(p) => void navigate({ to: '/recruitment/staffing-plans/$planId', params: { planId: p.id } })}
        />
      ) : null}
    </div>
  );
}

interface CreateValues {
  legalEntityId: UUID;
  planCode: string;
  name: string;
  period: [Dayjs, Dayjs];
}

function CreatePlanDrawer({ onClose, onSaved }: { onClose: () => void; onSaved: (p: StaffingPlan) => void }) {
  const { t } = useTranslation(PLANNING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CreateValues>();
  const create = useCreatePlan();
  const submit = async () => {
    let v: CreateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const saved = await create.mutateAsync({
        legalEntityId: v.legalEntityId,
        planCode: v.planCode.trim(),
        name: v.name.trim(),
        periodStart: v.period[0].format(ISO_DATE),
        periodEnd: v.period[1].format(ISO_DATE),
      });
      fb.created();
      onSaved(saved);
      onClose();
    } catch {
      // shown by the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('plan.create')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<CreateValues> form={form} layout="vertical">
        <Form.Item name="legalEntityId" label={t('common.legalEntity')} rules={[{ required: true }]}>
          <LegalEntitySelect />
        </Form.Item>
        <Form.Item name="planCode" label={t('plan.planCode')} rules={[{ required: true }]}>
          <Input maxLength={40} />
        </Form.Item>
        <Form.Item name="name" label={t('common.name')} rules={[{ required: true }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="period" label={t('common.period')} rules={[{ required: true }]}>
          <DatePicker.RangePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
