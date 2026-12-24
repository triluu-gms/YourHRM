import { useState } from 'react';
import { Button, DatePicker, Form, Input, Select, Space, Table, Tag } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { iso, LegalEntityName, LegalEntitySelect, PayComponentSelect, PayGroupPicker, toExclusiveEnd, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { RATE_DATE_RULES, RATE_TYPES, type FxPolicy, type NetScopeRule } from './api';
import { useCreateFxPolicy, useCreateNetScopeRule, useDeleteFxPolicy, useDeleteNetScopeRule, useFxPolicies, useNetScopeRules } from './queries';
import { COSTING_NS } from './i18n';

function DeleteButton({ onDelete }: { onDelete: () => Promise<unknown> }) {
  const { t } = useTranslation();
  const fb = useFeedback();
  return (
    <ConfirmButton
      size="small"
      danger
      icon={<DeleteOutlined />}
      title={t('common.confirmDelete')}
      onConfirm={async () => {
        try {
          await onDelete();
          fb.done(t('common.deleted'));
        } catch (e) {
          fb.failed(e);
        }
      }}
    >
      {t('action.delete')}
    </ConfirmButton>
  );
}

/** Exchange-rate policies of foreign-currency salaries (BR-PAY-013): rate type and date, per legal entity or tenant. */
export function FxPoliciesPage() {
  const { t } = useTranslation(COSTING_NS);
  const fb = useFeedback();
  const q = useFxPolicies();
  const create = useCreateFxPolicy();
  const remove = useDeleteFxPolicy();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<{ legalEntityId?: UUID; rateType: string; rateDateRule: string; validFrom: Dayjs; lastDay?: Dayjs | null }>();
  const submit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({ legalEntityId: v.legalEntityId ?? null, rateType: v.rateType, rateDateRule: v.rateDateRule, validFrom: iso(v.validFrom) as string, validTo: toExclusiveEnd(v.lastDay) });
      fb.created();
      setOpen(false);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <div>
      <PageHeader
        title={t('fx.title')}
        subTitle={t('fx.subTitle')}
        extra={
          <PermissionGate anyOf={P.FX_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => (create.reset(), form.resetFields(), setOpen(true))}>
              {t('fx.create')}
            </Button>
          </PermissionGate>
        }
      />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      <Table<FxPolicy>
        size="small"
        rowKey="id"
        loading={q.isLoading}
        dataSource={q.data ?? []}
        pagination={false}
        locale={{ emptyText: t('fx.empty') }}
        columns={[
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => (id ? <LegalEntityName id={id} /> : t('fx.tenantWide')) },
          { title: t('fx.rateType'), dataIndex: 'rateType', render: (v: string) => t(`rateType.${v}`) },
          { title: t('fx.rateDateRule'), dataIndex: 'rateDateRule', render: (v: string) => t(`rateDateRule.${v}`) },
          { title: t('field.validity'), key: 'v', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
          { title: '', key: 'a', render: (_, r) => <PermissionGate anyOf={P.FX_UPDATE}><DeleteButton onDelete={() => remove.mutateAsync({ id: r.id, version: r.version })} /></PermissionGate> },
        ]}
      />
      <FormDrawer open={open} onClose={() => setOpen(false)} title={t('fx.create')} onSubmit={submit} submitting={create.isPending} error={create.error}>
        <Form form={form} layout="vertical" initialValues={{ rateType: 'BANK_BUY', rateDateRule: 'PAY_DATE', validFrom: dayjs().startOf('month') }}>
          <Form.Item name="legalEntityId" label={t('field.legalEntity')} extra={t('fx.legalEntityHint')}>
            <LegalEntitySelect />
          </Form.Item>
          <Form.Item name="rateType" label={t('fx.rateType')} rules={[{ required: true }]}>
            <Select options={RATE_TYPES.map((r) => ({ value: r, label: t(`rateType.${r}`) }))} />
          </Form.Item>
          <Form.Item name="rateDateRule" label={t('fx.rateDateRule')} rules={[{ required: true }]}>
            <Select options={RATE_DATE_RULES.map((r) => ({ value: r, label: t(`rateDateRule.${r}`) }))} />
          </Form.Item>
          <Space>
            <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true }]}>
              <DatePicker />
            </Form.Item>
            <Form.Item name="lastDay" label={t('field.lastDay')}>
              <DatePicker />
            </Form.Item>
          </Space>
        </Form>
      </FormDrawer>
    </div>
  );
}

/** Which components the agreed net of a NET employee guarantees (BR-PAY-021), per pay group or tenant-wide. */
export function NetScopeRulesPage() {
  const { t } = useTranslation(COSTING_NS);
  const fb = useFeedback();
  const q = useNetScopeRules();
  const create = useCreateNetScopeRule();
  const remove = useDeleteNetScopeRule();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<{ payGroupId?: UUID; componentCodes: string[]; note?: string; validFrom: Dayjs; lastDay?: Dayjs | null }>();
  const submit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({ payGroupId: v.payGroupId ?? null, componentCodes: v.componentCodes, note: v.note?.trim() || null, validFrom: iso(v.validFrom) as string, validTo: toExclusiveEnd(v.lastDay) });
      fb.created();
      setOpen(false);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <div>
      <PageHeader
        title={t('netScope.title')}
        subTitle={t('netScope.subTitle')}
        extra={
          <PermissionGate anyOf={P.COMPONENT_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => (create.reset(), form.resetFields(), setOpen(true))}>
              {t('netScope.create')}
            </Button>
          </PermissionGate>
        }
      />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      <Table<NetScopeRule>
        size="small"
        rowKey="id"
        loading={q.isLoading}
        dataSource={q.data ?? []}
        pagination={false}
        locale={{ emptyText: t('netScope.empty') }}
        columns={[
          { title: t('netScope.payGroup'), dataIndex: 'payGroupId', render: (id?: UUID | null) => (id ? <code>{id.slice(0, 8)}…</code> : t('netScope.tenantWide')) },
          { title: t('netScope.components'), dataIndex: 'componentCodes', render: (codes: string[]) => codes.map((c) => <Tag key={c}>{c}</Tag>) },
          { title: t('field.validity'), key: 'v', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
          { title: t('field.note'), dataIndex: 'note' },
          { title: '', key: 'a', render: (_, r) => <PermissionGate anyOf={P.COMPONENT_UPDATE}><DeleteButton onDelete={() => remove.mutateAsync({ id: r.id, version: r.version })} /></PermissionGate> },
        ]}
      />
      <FormDrawer open={open} onClose={() => setOpen(false)} title={t('netScope.create')} onSubmit={submit} submitting={create.isPending} error={create.error}>
        <Form form={form} layout="vertical" initialValues={{ validFrom: dayjs().startOf('month') }}>
          <Form.Item name="payGroupId" label={t('netScope.payGroup')} extra={t('netScope.payGroupHint')}>
            <PayGroupPicker />
          </Form.Item>
          <Form.Item name="componentCodes" label={t('netScope.components')} rules={[{ required: true }]}>
            <PayComponentSelect mode="multiple" valueKind="code" />
          </Form.Item>
          <Space>
            <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true }]}>
              <DatePicker />
            </Form.Item>
            <Form.Item name="lastDay" label={t('field.lastDay')}>
              <DatePicker />
            </Form.Item>
          </Space>
          <Form.Item name="note" label={t('field.note')}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
