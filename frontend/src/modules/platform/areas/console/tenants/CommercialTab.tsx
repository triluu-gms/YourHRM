import { useState } from 'react';
import { AutoComplete, Button, Card, DatePicker, Form, Input, InputNumber, Modal, Select, Space, Switch, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate, formatMoney } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import {
  BILLING_CYCLES,
  ENTITLEMENT_SOURCES,
  MODULE_CODES,
  QUANTITY_BASES,
  type Entitlement,
  type Subscription,
  type SubscriptionItem,
} from '../api';
import {
  useAddModule,
  useAssignSubscription,
  useCommercial,
  useEndEntitlement,
  useEndModule,
  useGrantEntitlement,
  usePlans,
} from '../queries';
import { PlatformRoleGate } from '../session';
import { ConsoleProblem, ConsoleRoles, ConsoleStatus, num, useConsoleFeedback } from '../common';

const iso = (d?: Dayjs | null) => (d ? d.format(ISO_DATE) : null);
const validity = (from: string, to: string | null | undefined, open: string) => `${formatDate(from)} → ${to ? formatDate(to) : open}`;

/**
 * Subscriptions, module items and entitlements of a tenant (US-SAAS-007/008/010, COMMERCIAL_ADMIN). A module is
 * subscribed with its own dates, price and committed seats and ended on its last day (its data stays, read-only);
 * `core` is mandatory. BASELINE entitlements are always on and cannot be ended.
 */
export function CommercialTab({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const q = useCommercial(tenantId);
  const [drawer, setDrawer] = useState<'subscription' | 'module' | 'entitlement' | null>(null);
  const [ending, setEnding] = useState<{ kind: 'module'; item: SubscriptionItem } | { kind: 'entitlement'; item: Entitlement } | null>(null);
  const open = t('common.openEnded');
  const data = q.data;

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <ConsoleProblem error={q.error} />
      <Card
        size="small"
        title={t('commercial.subscriptions')}
        extra={
          <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
            <Button size="small" icon={<PlusOutlined />} onClick={() => setDrawer('subscription')}>
              {t('commercial.assign')}
            </Button>
          </PlatformRoleGate>
        }
      >
        <DataTable<Subscription>
          data={data?.subscriptions}
          isLoading={q.isLoading}
          columns={[
            { title: t('field.plan'), key: 'plan', render: (_: unknown, s) => `${s.planCode} v${s.planVersion}` },
            { title: t('field.billingCycle'), dataIndex: 'billingCycle', render: (c: string) => t(`cycle.${c}`, { defaultValue: c }) },
            { title: t('field.contract'), key: 'validity', render: (_: unknown, s) => validity(s.startDate, s.endDate, open) },
            { title: t('field.committedSeats'), dataIndex: 'committedSeats', align: 'right', render: (v?: number | null) => num(v) },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ConsoleStatus status={s} /> },
          ]}
        />
      </Card>
      <Card
        size="small"
        title={t('commercial.modules')}
        extra={
          <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
            <Button size="small" icon={<PlusOutlined />} onClick={() => setDrawer('module')}>
              {t('commercial.addModule')}
            </Button>
          </PlatformRoleGate>
        }
      >
        <DataTable<SubscriptionItem>
          data={data?.modules}
          isLoading={q.isLoading}
          columns={[
            { title: t('field.module'), dataIndex: 'itemCode', render: (c: string) => <span title={c}>{t(`module.${c}`, { defaultValue: c })}</span> },
            { title: t('field.quantityBasis'), dataIndex: 'quantityBasis', render: (b: string) => t(`basis.${b}`, { defaultValue: b }) },
            { title: t('field.contract'), key: 'validity', render: (_: unknown, m) => validity(m.startDate, m.endDate, open) },
            {
              title: t('field.price'),
              dataIndex: 'priceOverrideAmount',
              align: 'right',
              render: (v: number | string | null | undefined, m) => (v == null ? '—' : formatMoney(v, m.currencyCode ?? 'VND')),
            },
            { title: t('field.committedSeats'), dataIndex: 'committedSeats', align: 'right', render: (v?: number | null) => num(v) },
            {
              key: 'actions',
              render: (_: unknown, m) =>
                m.itemCode === 'core' || (m.endDate && dayjs(m.endDate).isBefore(dayjs(), 'day')) ? null : (
                  <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
                    <Button size="small" danger onClick={() => setEnding({ kind: 'module', item: m })}>
                      {t('commercial.endModule')}
                    </Button>
                  </PlatformRoleGate>
                ),
            },
          ]}
        />
      </Card>
      <Card
        size="small"
        title={t('commercial.entitlements')}
        extra={
          <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
            <Button size="small" icon={<PlusOutlined />} onClick={() => setDrawer('entitlement')}>
              {t('commercial.grant')}
            </Button>
          </PlatformRoleGate>
        }
      >
        <DataTable<Entitlement>
          data={data?.entitlements}
          isLoading={q.isLoading}
          columns={[
            { title: t('field.feature'), dataIndex: 'featureKey', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
            { title: t('field.source'), dataIndex: 'source', render: (s: string) => <Tag>{t(`source.${s}`, { defaultValue: s })}</Tag> },
            { title: t('field.enabled'), dataIndex: 'enabled', render: (e: boolean) => (e ? t('common.yes') : t('common.no')) },
            { title: t('field.limit'), dataIndex: 'limitValue', align: 'right', render: (v: number | string | null | undefined) => num(v) },
            { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: string | null) => id ?? t('commercial.allLegalEntities') },
            { title: t('field.validity'), key: 'validity', render: (_: unknown, e) => validity(e.validFrom, e.validTo, open) },
            {
              key: 'actions',
              render: (_: unknown, e) =>
                e.source === 'BASELINE' || e.validTo ? null : (
                  <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
                    <Button size="small" danger onClick={() => setEnding({ kind: 'entitlement', item: e })}>
                      {t('commercial.end')}
                    </Button>
                  </PlatformRoleGate>
                ),
            },
          ]}
        />
      </Card>
      {drawer === 'subscription' ? <AssignDrawer tenantId={tenantId} onClose={() => setDrawer(null)} /> : null}
      {drawer === 'module' ? <ModuleDrawer tenantId={tenantId} onClose={() => setDrawer(null)} /> : null}
      {drawer === 'entitlement' ? <GrantDrawer tenantId={tenantId} onClose={() => setDrawer(null)} /> : null}
      {ending ? <EndModal tenantId={tenantId} target={ending} onClose={() => setEnding(null)} /> : null}
    </Space>
  );
}

function AssignDrawer({ tenantId, onClose }: { tenantId: string; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm();
  const plans = usePlans();
  const assign = useAssignSubscription(tenantId);
  const feedback = useConsoleFeedback();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await assign.mutateAsync({
        planVersionId: v.planVersionId,
        billingCycle: v.billingCycle,
        startDate: iso(v.startDate) as string,
        endDate: iso(v.endDate),
        committedSeats: v.committedSeats ?? null,
        trial: !!v.trial,
      });
      feedback.done(t('common.saved'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('commercial.assign')} onSubmit={() => void submit().catch(() => undefined)} submitting={assign.isPending}>
      <ConsoleProblem error={assign.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical" initialValues={{ billingCycle: 'MONTHLY', startDate: dayjs().startOf('day'), trial: false }}>
        <Form.Item name="planVersionId" label={t('field.plan')} rules={[{ required: true }]}>
          <Select loading={plans.isLoading} options={(plans.data ?? []).map((p) => ({ value: p.id, label: `${p.planCode} v${p.version}` }))} />
        </Form.Item>
        <Form.Item name="billingCycle" label={t('field.billingCycle')}>
          <Select options={BILLING_CYCLES.map((c) => ({ value: c, label: t(`cycle.${c}`) }))} />
        </Form.Item>
        <Space wrap>
          <Form.Item name="startDate" label={t('field.startDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="endDate" label={t('field.endDate')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        <Form.Item name="committedSeats" label={t('field.committedSeats')}>
          <InputNumber min={0} precision={0} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="trial" label={t('field.trial')} valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function ModuleDrawer({ tenantId, onClose }: { tenantId: string; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm();
  const add = useAddModule(tenantId);
  const feedback = useConsoleFeedback();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await add.mutateAsync({
        code: String(v.code).trim(),
        startDate: iso(v.startDate) as string,
        endDate: iso(v.endDate),
        priceOverride: v.priceOverride ?? null,
        quantityBasis: v.quantityBasis,
        committedSeats: v.committedSeats ?? null,
      });
      feedback.done(t('common.saved'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('commercial.addModule')} onSubmit={() => void submit().catch(() => undefined)} submitting={add.isPending}>
      <ConsoleProblem error={add.error} style={{ marginBottom: 12 }} />
      <Typography.Paragraph type="secondary">{t('commercial.moduleHint')}</Typography.Paragraph>
      <Form form={form} layout="vertical" initialValues={{ quantityBasis: 'PEPM', startDate: dayjs().startOf('day') }}>
        <Form.Item
          name="code"
          label={t('field.module')}
          extra={t('commercial.addonHint')}
          rules={[{ required: true }, { pattern: /^(core|hr|att|pay|rec|addon\.[a-z0-9_.-]+)$/, message: t('validation.module') }]}
        >
          <AutoComplete options={MODULE_CODES.map((m) => ({ value: m, label: `${m} · ${t(`module.${m}`)}` }))} />
        </Form.Item>
        <Form.Item name="quantityBasis" label={t('field.quantityBasis')}>
          <Select options={QUANTITY_BASES.map((b) => ({ value: b, label: t(`basis.${b}`) }))} />
        </Form.Item>
        <Space wrap>
          <Form.Item name="startDate" label={t('field.startDate')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="endDate" label={t('field.lastDay')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        <Form.Item name="priceOverride" label={t('field.priceVnd')}>
          <InputNumber min={0} precision={0} style={{ width: 240 }} />
        </Form.Item>
        <Form.Item name="committedSeats" label={t('field.committedSeats')}>
          <InputNumber min={0} precision={0} style={{ width: 200 }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function GrantDrawer({ tenantId, onClose }: { tenantId: string; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm();
  const grant = useGrantEntitlement(tenantId);
  const feedback = useConsoleFeedback();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await grant.mutateAsync({
        featureKey: String(v.featureKey).trim(),
        legalEntityId: v.legalEntityId?.trim() || null,
        enabled: v.enabled,
        limitValue: v.limitValue ?? null,
        source: v.source,
        validFrom: iso(v.validFrom),
        validTo: iso(v.validTo),
      });
      feedback.done(t('common.saved'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('commercial.grant')} onSubmit={() => void submit().catch(() => undefined)} submitting={grant.isPending}>
      <ConsoleProblem error={grant.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical" initialValues={{ enabled: true, source: 'OVERRIDE', validFrom: dayjs().startOf('day') }}>
        <Form.Item name="featureKey" label={t('field.feature')} rules={[{ required: true, whitespace: true }]}>
          <Input placeholder="module.pay" />
        </Form.Item>
        <Form.Item name="source" label={t('field.source')}>
          <Select options={ENTITLEMENT_SOURCES.map((s) => ({ value: s, label: t(`source.${s}`) }))} />
        </Form.Item>
        <Form.Item name="enabled" label={t('field.enabled')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item name="limitValue" label={t('field.limit')}>
          <InputNumber min={0} style={{ width: 200 }} />
        </Form.Item>
        <Form.Item name="legalEntityId" label={t('field.legalEntityId')} extra={t('commercial.legalEntityHint')}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="validFrom" label={t('field.validFrom')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="validTo" label={t('field.validTo')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
      </Form>
    </FormDrawer>
  );
}

function EndModal({
  tenantId,
  target,
  onClose,
}: {
  tenantId: string;
  target: { kind: 'module'; item: SubscriptionItem } | { kind: 'entitlement'; item: Entitlement };
  onClose: () => void;
}) {
  const { t } = useTranslation(CONSOLE_NS);
  const [date, setDate] = useState<Dayjs | null>(dayjs().startOf('day'));
  const endModule = useEndModule(tenantId);
  const endEntitlement = useEndEntitlement(tenantId);
  const feedback = useConsoleFeedback();
  const mutation = target.kind === 'module' ? endModule : endEntitlement;
  const submit = async () => {
    try {
      if (target.kind === 'module') await endModule.mutateAsync({ itemId: target.item.id, lastDay: iso(date) });
      else await endEntitlement.mutateAsync({ entitlementId: target.item.id, validTo: iso(date) });
      feedback.done(t('common.saved'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  const label =
    target.kind === 'module'
      ? t('commercial.endModuleTitle', { module: t(`module.${target.item.itemCode}`, { defaultValue: target.item.itemCode }) })
      : t('commercial.endEntitlementTitle', { feature: target.item.featureKey });
  return (
    <Modal
      open
      title={label}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={t('action.confirm')}
      cancelText={t('action.cancel')}
      okButtonProps={{ danger: true, loading: mutation.isPending }}
    >
      <ConsoleProblem error={mutation.error} style={{ marginBottom: 12 }} />
      <Typography.Paragraph type="secondary">
        {target.kind === 'module' ? t('commercial.endModuleHint') : t('commercial.endEntitlementHint')}
      </Typography.Paragraph>
      <DatePicker
        format={DATE_FORMAT}
        value={date}
        onChange={setDate}
        aria-label={target.kind === 'module' ? t('field.lastDay') : t('field.validTo')}
      />
    </Modal>
  );
}
