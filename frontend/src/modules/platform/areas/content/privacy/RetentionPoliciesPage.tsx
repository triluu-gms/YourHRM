import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Select, Space, Switch, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate } from '../shared/operator';
import { CONTENT_NS } from '../i18n';
import { ANCHORS, RETENTION_ACTIONS, parsePeriod, toPeriod, type PolicyRow } from './api';
import { usePutRetention, usePutRetentionApply, useRetentionPolicies } from './queries';
import { ReasonModal } from '../../console/common';

/** "P10Y6M" as "10 years 6 months" in the UI language. */
export function usePeriodLabel() {
  const { t } = useTranslation(CONTENT_NS);
  return (p?: string | null) => {
    const v = parsePeriod(p);
    if (!v) return p ?? '—';
    const parts = [v.years ? t('ret.years', { count: v.years }) : '', v.months ? t('ret.months', { count: v.months }) : '', v.days ? t('ret.days', { count: v.days }) : ''];
    return parts.filter(Boolean).join(' ') || p;
  };
}

/** The platform retention register: period, statutory floor, anchor and action per data category (US-SAAS-039). */
export function RetentionPoliciesPage() {
  const { t } = useTranslation(CONTENT_NS);
  const period = usePeriodLabel();
  const q = useRetentionPolicies();
  const [editing, setEditing] = useState<PolicyRow | 'new' | null>(null);
  const [switching, setSwitching] = useState<PolicyRow | null>(null);
  const apply = usePutRetentionApply();
  const feedback = useFeedback();
  const doSwitch = async (reason: string) => {
    if (!switching) return;
    try {
      await apply.mutateAsync({ category: switching.dataCategory, enabled: !switching.applyEnabled, reason });
      feedback.saved();
      setSwitching(null);
    } catch {
      // shown in the modal
    }
  };
  return (
    <div>
      <PageHeader
        title={t('ret.title')}
        subTitle={t('ret.subTitle')}
        extra={
          <RoleGate anyOf={R.LEGAL_PUBLISHER}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('ret.new')}
            </Button>
          </RoleGate>
        }
      />
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('ret.applyHint')} />
      <DataTable<PolicyRow>
        rowKey="dataCategory"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('ret.category'), dataIndex: 'dataCategory', render: (c: string, p) => (<span>{c}{p.global ? null : <Tag style={{ marginLeft: 4 }}>{t('ret.tenantOnly')}</Tag>}</span>) },
          { title: t('ret.retentionPeriod'), dataIndex: 'retentionPeriod', render: (p: string) => period(p) },
          { title: t('ret.legalFloor'), dataIndex: 'legalFloor', render: (p?: string | null) => (p ? period(p) : '—') },
          { title: t('ret.anchor'), dataIndex: 'anchorEvent', render: (a: string) => t(`ret.anchorValue.${a}`, { defaultValue: a }) },
          { title: t('ret.action'), dataIndex: 'action', render: (a: string) => <Tag>{t(`ret.actionValue.${a}`, { defaultValue: a })}</Tag> },
          {
            title: t('ret.apply'),
            dataIndex: 'applyEnabled',
            render: (on: boolean | undefined, p) => (
              <Space>
                <Tag color={on ? 'red' : 'default'}>{on ? t('ret.applyOn') : t('ret.applyOff')}</Tag>
                <RoleGate anyOf={R.LEGAL_PUBLISHER}>
                  <Switch size="small" checked={!!on} aria-label={t('ret.applySwitch', { category: p.dataCategory })} onChange={() => setSwitching(p)} />
                </RoleGate>
              </Space>
            ),
          },
          {
            title: '',
            key: 'edit',
            render: (_: unknown, p) => (
              <RoleGate anyOf={R.LEGAL_PUBLISHER}>
                <Button size="small" onClick={() => setEditing(p)}>
                  {t('common.edit')}
                </Button>
              </RoleGate>
            ),
          },
        ]}
      />
      <ReasonModal
        key={switching?.dataCategory ?? 'none'}
        open={!!switching}
        danger={!switching?.applyEnabled}
        title={switching?.applyEnabled ? t('ret.applyOffTitle', { category: switching.dataCategory }) : t('ret.applyOnTitle', { category: switching?.dataCategory ?? '' })}
        label={t('ret.applyReason')}
        onCancel={() => setSwitching(null)}
        onSubmit={(reason) => void doSwitch(reason)}
        submitting={apply.isPending}
        error={apply.error}
      >
        {switching?.applyEnabled ? t('ret.applyOffHint') : t('ret.applyOnHint')}
      </ReasonModal>
      {editing ? <PolicyDrawer policy={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

interface PolicyForm {
  dataCategory: string;
  years?: number | null;
  months?: number | null;
  floorYears?: number | null;
  floorMonths?: number | null;
  anchorEvent: string;
  action: string;
}

function PolicyDrawer({ policy, onClose }: { policy?: PolicyRow; onClose: () => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<PolicyForm>();
  const put = usePutRetention();
  const feedback = useFeedback();
  const p = parsePeriod(policy?.retentionPeriod);
  const f = parsePeriod(policy?.legalFloor);
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const retentionPeriod = toPeriod(v.years, v.months);
    if (!retentionPeriod) {
      form.setFields([{ name: 'years', errors: [t('ret.periodRequired')] }]);
      return;
    }
    try {
      await put.mutateAsync({
        category: v.dataCategory.trim(),
        body: { retentionPeriod, legalFloor: toPeriod(v.floorYears, v.floorMonths), anchorEvent: v.anchorEvent, action: v.action },
      });
      feedback.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={policy ? policy.dataCategory : t('ret.new')} onSubmit={() => void submit()} submitting={put.isPending} error={put.error}>
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          dataCategory: policy?.dataCategory,
          years: p?.years || null,
          months: p?.months || null,
          floorYears: f?.years || null,
          floorMonths: f?.months || null,
          anchorEvent: policy?.anchorEvent ?? 'EMPLOYMENT_END',
          action: policy?.action ?? 'ANONYMISE',
        }}
      >
        <Form.Item name="dataCategory" label={t('ret.category')} rules={[{ required: true, pattern: /^[A-Z][A-Z0-9_]*$/, message: t('ret.categoryRule') }]}>
          <Input disabled={!!policy} placeholder="PAYROLL_RECORD" />
        </Form.Item>
        <Space wrap>
          <Form.Item name="years" label={t('ret.retentionYears')}>
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item name="months" label={t('ret.retentionMonths')}>
            <InputNumber min={0} max={11} />
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="floorYears" label={t('ret.floorYears')}>
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item name="floorMonths" label={t('ret.floorMonths')}>
            <InputNumber min={0} max={11} />
          </Form.Item>
        </Space>
        <Form.Item name="anchorEvent" label={t('ret.anchor')} rules={[{ required: true }]}>
          <Select options={ANCHORS.map((a) => ({ value: a, label: t(`ret.anchorValue.${a}`) }))} />
        </Form.Item>
        <Form.Item name="action" label={t('ret.action')} rules={[{ required: true }]}>
          <Select options={RETENTION_ACTIONS.map((a) => ({ value: a, label: t(`ret.actionValue.${a}`) }))} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
