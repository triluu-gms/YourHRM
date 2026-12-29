import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Popconfirm, Select, Space, Switch, Tabs } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, FormDrawer, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { ReasonModal, useConsoleFeedback, useTarget } from '../console/common';
import { usePlatformRole } from '../console/session';
import type { Campaign, SignupRow } from './api';
import { BillingProblem, BillingRoles, BillingStatus } from './common';
import { useApproveSignup, useCampaigns, usePlans, useRejectSignup, useSaveCampaign, useSignups } from './queries';
import { BILLING_NS } from './i18n';

/** Self-service trials (BR-SAAS-004/005): sign-ups held for review (possible duplicates) and trial campaigns. */
export function TrialsPage() {
  const { t } = useTranslation(BILLING_NS);
  return (
    <div>
      <PageHeader title={t('trials.title')} subTitle={t('trials.subTitle')} />
      <Tabs
        destroyOnHidden
        items={[
          { key: 'signups', label: t('trials.signups'), children: <SignupsTab /> },
          { key: 'campaigns', label: t('trials.campaigns'), children: <CampaignsTab /> },
        ]}
      />
    </div>
  );
}

function SignupsTab() {
  const { t } = useTranslation(BILLING_NS);
  const [status, setStatus] = useState<string | undefined>('REVIEW');
  const q = useSignups(status);
  const approve = useApproveSignup();
  const reject = useRejectSignup();
  const rejecting = useTarget<SignupRow>();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const fb = useConsoleFeedback();
  return (
    <>
      <Select
        allowClear
        style={{ width: 220, marginBottom: 12 }}
        value={status}
        onChange={setStatus}
        options={['REVIEW', 'PENDING_OTP', 'PENDING_PHONE_OTP', 'PROVISIONED', 'REJECTED', 'EXPIRED', 'LOCKED', 'FAILED'].map((s) => ({ value: s, label: t(`status.${s}`) }))}
      />
      <BillingProblem error={approve.error} style={{ marginBottom: 12 }} />
      <DataTable<SignupRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
          { title: t('field.company'), dataIndex: 'companyName' },
          { title: t('field.taxCode'), dataIndex: 'taxCode' },
          { title: t('field.email'), dataIndex: 'email' },
          { title: t('field.fullName'), dataIndex: 'fullName' },
          { title: t('trials.duplicate'), dataIndex: 'duplicateReason', render: (d: string | null) => (d ? t(`duplicate.${d}`, { defaultValue: d }) : '') },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) =>
              canEdit && r.status === 'REVIEW' ? (
                <Space>
                  <Popconfirm
                    title={t('trials.approveConfirm')}
                    okText={t('action.confirm')}
                    cancelText={t('action.cancel')}
                    onConfirm={() => approve.mutate(r.id, { onSuccess: () => fb.done(t('trials.approved')) })}
                  >
                    <Button size="small" type="primary">
                      {t('action.approve')}
                    </Button>
                  </Popconfirm>
                  <Button size="small" danger onClick={() => rejecting.open(r)}>
                    {t('action.reject')}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      <ReasonModal
        open={!!rejecting.target}
        title={t('trials.reject')}
        danger
        onCancel={rejecting.close}
        submitting={reject.isPending}
        error={reject.error}
        onSubmit={(reason) => {
          const s = rejecting.target;
          if (s) reject.mutate({ id: s.id, reason }, { onSuccess: () => rejecting.close() });
        }}
      />
    </>
  );
}

interface CampaignForm {
  code: string;
  name: string;
  planVersionId: UUID;
  trialDays: number;
  employeeLimit?: number;
  purgeAfterDays: number;
  isDefault: boolean;
  active: boolean;
}

function CampaignsTab() {
  const { t } = useTranslation(BILLING_NS);
  const q = useCampaigns();
  const plans = usePlans();
  const save = useSaveCampaign();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const [editing, setEditing] = useState<Partial<Campaign> | null>(null);
  const [form] = Form.useForm<CampaignForm>();
  const fb = useConsoleFeedback();
  const versions = (plans.data ?? []).flatMap((p) => p.versions.filter((v) => v.status === 'PUBLISHED').map((v) => ({ value: v.id, label: `${p.plan.code} v${v.version}` })));
  const submit = async () => {
    let v: CampaignForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ ...v, code: v.code.trim(), name: v.name.trim(), employeeLimit: v.employeeLimit ?? null });
      fb.done(t('trials.campaignSaved'));
      setEditing(null);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <>
      {canEdit ? (
        <Button type="primary" icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setEditing({ trialDays: 14, purgeAfterDays: 30, active: true, isDefault: false })}>
          {t('trials.newCampaign')}
        </Button>
      ) : null}
      <DataTable<Campaign>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(r) => ({ onClick: () => canEdit && setEditing(r), style: { cursor: canEdit ? 'pointer' : undefined } })}
        columns={[
          { title: t('field.code'), dataIndex: 'code' },
          { title: t('field.name'), dataIndex: 'name' },
          { title: t('trials.trialDays'), dataIndex: 'trialDays', align: 'right' },
          { title: t('trials.employeeLimit'), dataIndex: 'employeeLimit', align: 'right' },
          { title: t('trials.purgeAfterDays'), dataIndex: 'purgeAfterDays', align: 'right' },
          { title: t('catalogue.default'), dataIndex: 'isDefault', render: (d: boolean) => (d ? t('common.yes') : '') },
          { title: t('field.active'), dataIndex: 'active', render: (a: boolean) => (a ? t('common.yes') : t('common.no')) },
        ]}
      />
      <FormDrawer open={!!editing} onClose={() => setEditing(null)} title={t('trials.campaign')} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
        {editing ? (
          <Form<CampaignForm> form={form} layout="vertical" initialValues={editing} preserve={false}>
            {versions.length === 0 && !plans.isLoading ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('trials.noPublishedPlan')} /> : null}
            <Form.Item name="code" label={t('field.code')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
              <Input maxLength={40} disabled={!!editing.id} />
            </Form.Item>
            <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
              <Input maxLength={200} />
            </Form.Item>
            <Form.Item name="planVersionId" label={t('field.plan')} rules={[{ required: true, message: t('validation.required') }]}>
              <Select options={versions} loading={plans.isLoading} />
            </Form.Item>
            <Form.Item name="trialDays" label={t('trials.trialDays')} rules={[{ required: true, message: t('validation.required') }]}>
              <InputNumber min={1} max={90} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="employeeLimit" label={t('trials.employeeLimit')}>
              <InputNumber min={1} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="purgeAfterDays" label={t('trials.purgeAfterDays')} rules={[{ required: true, message: t('validation.required') }]}>
              <InputNumber min={1} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="isDefault" label={t('catalogue.default')} valuePropName="checked">
              <Switch />
            </Form.Item>
            <Form.Item name="active" label={t('field.active')} valuePropName="checked">
              <Switch />
            </Form.Item>
          </Form>
        ) : null}
      </FormDrawer>
    </>
  );
}
