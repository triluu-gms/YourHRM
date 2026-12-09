import { useState } from 'react';
import { Button, Form, Input, Select, Switch, Tag } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer } from '@/shared/components';
import { CONSOLE_NS } from '../i18n';
import type { BillingParty, BillingPartyInput } from '../api';
import { useBillingParties, useSaveBillingParty } from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles, useConsoleFeedback } from '../common';

const MST = /^[0-9]{10}(-[0-9]{3})?$|^[0-9]{12}$/;
const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * Billing parties of a tenant (US-SAAS-003, COMMERCIAL_ADMIN): buyer tax code, name, address, e-invoice identity and
 * the Core legal entities billed to each party (soft links by id; each legal entity at most one party).
 */
export function BillingPartiesTab({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const q = useBillingParties(tenantId);
  const [editing, setEditing] = useState<BillingParty | 'new' | null>(null);
  return (
    <div>
      <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
        <Button type="primary" icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setEditing('new')}>
          {t('billing.add')}
        </Button>
      </PlatformRoleGate>
      <DataTable<BillingParty>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.buyerTaxCode'), dataIndex: 'buyerTaxCode' },
          { title: t('field.buyerName'), dataIndex: 'buyerName' },
          { title: t('field.buyerAddress'), dataIndex: 'buyerAddress' },
          {
            title: t('field.einvoiceEmail'),
            dataIndex: 'einvoiceEmail',
            render: (e: string | null | undefined, r) => [e, r.einvoiceReceiver].filter(Boolean).join(' · ') || '—',
          },
          { title: t('billing.legalEntities'), dataIndex: 'legalEntityIds', render: (ids: string[]) => ids.length },
          {
            title: t('field.status'),
            dataIndex: 'active',
            render: (a: boolean) => <Tag color={a ? 'green' : 'default'}>{a ? t('status.ACTIVE') : t('status.INACTIVE')}</Tag>,
          },
          {
            key: 'actions',
            render: (_: unknown, r) => (
              <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
                <Button size="small" icon={<EditOutlined />} aria-label={t('action.edit')} onClick={() => setEditing(r)} />
              </PlatformRoleGate>
            ),
          },
        ]}
      />
      {editing ? <BillingPartyDrawer tenantId={tenantId} party={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

function BillingPartyDrawer({ tenantId, party, onClose }: { tenantId: string; party: BillingParty | null; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm<BillingPartyInput>();
  const save = useSaveBillingParty(tenantId);
  const feedback = useConsoleFeedback();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await save.mutateAsync({
        partyId: party?.id,
        version: party?.version,
        body: {
          ...v,
          einvoiceEmail: v.einvoiceEmail?.trim() || null,
          einvoiceReceiver: v.einvoiceReceiver?.trim() || null,
          legalEntityIds: v.legalEntityIds ?? [],
        },
      });
      feedback.done(t('common.saved'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={party ? t('billing.edit') : t('billing.add')}
      onSubmit={() => void submit().catch(() => undefined)}
      submitting={save.isPending}
    >
      <ConsoleProblem error={save.error} style={{ marginBottom: 12 }} />
      <Form
        form={form}
        layout="vertical"
        initialValues={party ?? { active: true, legalEntityIds: [] }}
      >
        <Form.Item name="buyerTaxCode" label={t('field.buyerTaxCode')} rules={[{ required: true }, { pattern: MST, message: t('validation.taxCode') }]}>
          <Input maxLength={14} />
        </Form.Item>
        <Form.Item name="buyerName" label={t('field.buyerName')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="buyerAddress" label={t('field.buyerAddress')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="einvoiceEmail" label={t('field.einvoiceEmail')} rules={[{ type: 'email' }]}>
          <Input />
        </Form.Item>
        <Form.Item name="einvoiceReceiver" label={t('field.einvoiceReceiver')}>
          <Input />
        </Form.Item>
        <Form.Item
          name="legalEntityIds"
          label={t('billing.legalEntityIds')}
          extra={t('billing.legalEntityHint')}
          rules={[
            {
              validator: (_, ids?: string[]) =>
                (ids ?? []).every((id) => UUID_RE.test(id)) ? Promise.resolve() : Promise.reject(new Error(t('validation.uuid'))),
            },
          ]}
        >
          <Select mode="tags" tokenSeparators={[',', ' ']} open={false} />
        </Form.Item>
        <Form.Item name="active" label={t('billing.active')} valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
