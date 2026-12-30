import { useState } from 'react';
import { Button, DatePicker, Form, Input, InputNumber, Select, Space, Table, Tabs } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney, ISO_DATE } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { QUALIFYING_CONDITIONS, type ProgramCommand, type Referral, type ReferralProgram } from './api';
import { usePrograms, useReferralActions, useReferrals, useSaveProgram } from './queries';
import { CodeTag, NS, ReasonButton } from './components';

function ReferralsTab() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const referrals = useReferrals();
  const actions = useReferralActions();
  return (
    <>
      {referrals.error ? <ProblemAlert error={referrals.error} style={{ marginBottom: 12 }} /> : null}
      <Table<Referral>
        rowKey="id"
        size="middle"
        loading={referrals.isLoading}
        dataSource={referrals.data ?? []}
        scroll={{ x: 'max-content' }}
        columns={[
          { title: t('common.candidate'), dataIndex: 'candidateName' },
          { title: t('common.opening'), dataIndex: 'openingTitle' },
          { title: t('referrals.program'), render: (_, r) => r.programCode ?? '' },
          { title: t('common.date'), render: (_, r) => formatDateTime(r.submittedAt) },
          { title: t('common.status'), render: (_, r) => <CodeTag group="referralStatus" code={r.status} /> },
          { title: t('referrals.bonus'), render: (_, r) => (r.bonusAmount != null ? formatMoney(r.bonusAmount) : '') },
          {
            title: t('common.actions'),
            render: (_, r) =>
              ['SUBMITTED', 'CONSENT_PENDING'].includes(r.status) ? (
                <PermissionGate anyOf={P.REFERRAL_UPDATE}>
                  <Space>
                    <Button
                      size="small"
                      onClick={() =>
                        actions.accept.mutateAsync(r.id).then(() => feedback.done(t('referrals.accepted'))).catch(feedback.failed)
                      }
                    >
                      {t('referrals.accept')}
                    </Button>
                    <ReasonButton
                      size="small"
                      label={t('referrals.reject')}
                      onConfirm={(reason) => actions.reject.mutateAsync({ id: r.id, reason }).catch(feedback.failed)}
                    />
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
    </>
  );
}

interface ProgramForm extends Omit<ProgramCommand, 'validFrom' | 'validTo'> {
  code: string;
  validFrom: dayjs.Dayjs;
  validTo?: dayjs.Dayjs | null;
}

function ProgramsTab() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const programs = usePrograms();
  const save = useSaveProgram();
  const [editing, setEditing] = useState<ReferralProgram | 'new' | null>(null);
  const [form] = Form.useForm<ProgramForm>();
  const condition = Form.useWatch('qualifyingCondition', form);

  const openEditor = (p: ReferralProgram | 'new') => {
    setEditing(p);
    form.setFieldsValue(
      p === 'new'
        ? { qualifyingCondition: 'PASSED_PROBATION', validFrom: dayjs(), bonusAmount: 0 }
        : { ...p, validFrom: dayjs(p.validFrom), validTo: p.validTo ? dayjs(p.validTo) : null },
    );
  };

  return (
    <>
      <PermissionGate anyOf={P.REFERRAL_PROGRAM_UPDATE}>
        <Button type="primary" style={{ marginBottom: 12 }} onClick={() => openEditor('new')}>
          {t('referrals.newProgram')}
        </Button>
      </PermissionGate>
      {programs.error ? <ProblemAlert error={programs.error} style={{ marginBottom: 12 }} /> : null}
      <Table<ReferralProgram>
        rowKey="id"
        size="middle"
        loading={programs.isLoading}
        dataSource={programs.data ?? []}
        onRow={(p) => ({ onClick: () => openEditor(p) })}
        columns={[
          { title: t('referrals.code'), dataIndex: 'code' },
          { title: t('referrals.name'), dataIndex: 'name' },
          { title: t('referrals.bonus'), render: (_, p) => formatMoney(p.bonusAmount, p.currencyCode) },
          { title: t('referrals.condition'), render: (_, p) => t(`condition.${p.qualifyingCondition}`) },
          { title: t('referrals.validFrom'), render: (_, p) => formatDate(p.validFrom) },
          { title: t('referrals.validTo'), render: (_, p) => formatDate(p.validTo) },
          { title: t('common.status'), dataIndex: 'status' },
        ]}
      />
      <FormDrawer
        open={editing !== null}
        onClose={() => setEditing(null)}
        title={editing === 'new' ? t('referrals.newProgram') : editing?.name}
        submitting={save.isPending}
        error={save.error}
        onSubmit={() =>
          form.validateFields().then((v) =>
            save
              .mutateAsync({
                code: v.code,
                body: {
                  name: v.name,
                  bonusAmount: v.bonusAmount,
                  componentCode: v.componentCode || null,
                  qualifyingCondition: v.qualifyingCondition,
                  qualifyingDays: v.qualifyingCondition === 'DAYS_AFTER_START' ? v.qualifyingDays : null,
                  validFrom: v.validFrom.format(ISO_DATE),
                  validTo: v.validTo ? v.validTo.format(ISO_DATE) : null,
                  status: v.status ?? 'ACTIVE',
                },
              })
              .then(() => {
                feedback.saved();
                setEditing(null);
              }),
          ).catch(() => undefined)
        }
      >
        <Form form={form} layout="vertical">
          <Form.Item name="code" label={t('referrals.code')} rules={[{ required: true, pattern: /^[A-Z][A-Z0-9_]{1,39}$/ }]}>
            <Input disabled={editing !== 'new'} />
          </Form.Item>
          <Form.Item name="name" label={t('referrals.name')} rules={[{ required: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="bonusAmount" label={t('referrals.bonus')} rules={[{ required: true }]}>
            <InputNumber min={0} step={100000} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="componentCode" label={t('referrals.component')}>
            <Input />
          </Form.Item>
          <Form.Item name="qualifyingCondition" label={t('referrals.condition')} rules={[{ required: true }]}>
            <Select options={QUALIFYING_CONDITIONS.map((c) => ({ value: c, label: t(`condition.${c}`) }))} />
          </Form.Item>
          {condition === 'DAYS_AFTER_START' ? (
            <Form.Item name="qualifyingDays" label={t('referrals.days')} rules={[{ required: true }]}>
              <InputNumber min={1} />
            </Form.Item>
          ) : null}
          <Form.Item name="validFrom" label={t('referrals.validFrom')} rules={[{ required: true }]}>
            <DatePicker />
          </Form.Item>
          <Form.Item name="validTo" label={t('referrals.validTo')}>
            <DatePicker />
          </Form.Item>
          <Form.Item name="status" label={t('common.status')}>
            <Select options={['ACTIVE', 'DRAFT', 'INACTIVE'].map((s) => ({ value: s, label: s }))} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </>
  );
}

/** `/recruitment/referrals`: referred candidates (consent gate) and referral programmes (BR-REC-055..057). */
export function ReferralsPage() {
  const { t } = useTranslation(NS);
  return (
    <div>
      <PageHeader title={t('referrals.title')} subTitle={t('referrals.subTitle')} />
      <Tabs
        items={[
          { key: 'referrals', label: t('referrals.referrals'), children: <ReferralsTab /> },
          { key: 'programs', label: t('referrals.programs'), children: <ProgramsTab /> },
        ]}
      />
    </div>
  );
}
