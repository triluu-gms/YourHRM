import { useMemo, useState } from 'react';
import { Button, Card, Checkbox, DatePicker, Descriptions, Form, Input, InputNumber, Select, Space, Steps, Switch } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PageHeader } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { BILLING_CYCLES, MODULE_CODES, type ProvisionTenant, type Run } from '../api';
import { usePlans, useProvision } from '../queries';
import { ConsoleProblem } from '../common';
import { ProvisioningSteps } from './ProvisioningSteps';

interface WizardValues {
  slug: string;
  name: string;
  trial: boolean;
  tier: 'SHARED' | 'DEDICATED';
  locale: string;
  timeZone: string;
  buyerTaxCode: string;
  buyerName: string;
  buyerAddress: string;
  einvoiceEmail?: string;
  einvoiceReceiver?: string;
  leCode: string;
  legalNameVi: string;
  legalNameEn?: string;
  leTaxCode: string;
  adminUnitCode?: string;
  addressLine?: string;
  planVersionId: string;
  billingCycle: string;
  startDate: Dayjs;
  endDate?: Dayjs | null;
  committedSeats?: number | null;
  modules: string[];
  ownerEmail: string;
  ownerName: string;
  ownerLocale: string;
}

const STEP_FIELDS: (keyof WizardValues)[][] = [
  ['slug', 'name', 'trial', 'tier', 'locale', 'timeZone'],
  ['buyerTaxCode', 'buyerName', 'buyerAddress', 'einvoiceEmail', 'einvoiceReceiver'],
  ['leCode', 'legalNameVi', 'legalNameEn', 'leTaxCode', 'adminUnitCode', 'addressLine'],
  ['planVersionId', 'billingCycle', 'startDate', 'endDate', 'committedSeats', 'modules'],
  ['ownerEmail', 'ownerName', 'ownerLocale'],
];

const SLUG = /^[a-z0-9][a-z0-9-]{1,40}[a-z0-9]$/;
const MST = /^[0-9]{10}(-[0-9]{3})?$|^[0-9]{12}$/;

const blank = (v?: string | null) => (v && v.trim() ? v.trim() : null);

/** The wizard's values → `ProvisionTenant` (US-SAAS-004). */
export function toProvisionRequest(v: WizardValues): ProvisionTenant {
  return {
    slug: v.slug.trim(),
    name: v.name.trim(),
    trial: v.trial,
    tier: v.tier ?? 'SHARED',
    locale: v.locale,
    timeZone: v.timeZone,
    billingParty: {
      buyerTaxCode: v.buyerTaxCode.trim(),
      buyerName: v.buyerName.trim(),
      buyerAddress: v.buyerAddress.trim(),
      einvoiceEmail: blank(v.einvoiceEmail),
      einvoiceReceiver: blank(v.einvoiceReceiver),
    },
    legalEntity: {
      code: v.leCode.trim(),
      legalNameVi: v.legalNameVi.trim(),
      legalNameEn: blank(v.legalNameEn),
      taxCode: v.leTaxCode.trim(),
      adminUnitCode: blank(v.adminUnitCode),
      addressLine: blank(v.addressLine),
    },
    subscription: {
      planVersionId: v.planVersionId,
      billingCycle: v.billingCycle,
      startDate: v.startDate.format(ISO_DATE),
      endDate: v.endDate ? v.endDate.format(ISO_DATE) : null,
      committedSeats: v.committedSeats ?? null,
      modules: Array.from(new Set(['core', ...(v.modules ?? [])])).map((code) => ({ code })),
    },
    owner: { email: v.ownerEmail.trim(), fullName: v.ownerName.trim(), locale: v.ownerLocale },
  };
}

function newKey() {
  return globalThis.crypto?.randomUUID?.() ?? `${Date.now()}-${Math.random().toString(16).slice(2)}`;
}

/**
 * Assisted provisioning wizard (US-SAAS-004, COMMERCIAL_ADMIN): tenant, billing party, first legal entity, plan and
 * modules with contract dates and committed seats, owner contact; then the saga's step-by-step progress, with the
 * automatic rollback shown when a step fails.
 */
export function ProvisionTenantPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const [form] = Form.useForm<WizardValues>();
  const [current, setCurrent] = useState(0);
  const [run, setRun] = useState<Run | null>(null);
  const [key, setKey] = useState(newKey);
  const plans = usePlans();
  const provision = useProvision();

  const titles = ['tenant', 'billing', 'legalEntity', 'subscription', 'owner', 'review'].map((s) => t(`provision.step.${s}`));
  const initial = useMemo<Partial<WizardValues>>(
    () => ({
      trial: false,
      tier: 'SHARED',
      locale: 'vi-VN',
      timeZone: 'Asia/Ho_Chi_Minh',
      billingCycle: 'MONTHLY',
      startDate: dayjs().startOf('day'),
      modules: ['core'],
      ownerLocale: 'vi-VN',
    }),
    [],
  );

  const next = async () => {
    await form.validateFields(STEP_FIELDS[current]);
    setCurrent((c) => c + 1);
  };

  const submit = async () => {
    const values = form.getFieldsValue(true) as WizardValues;
    setRun(null);
    try {
      setRun(await provision.mutateAsync({ body: toProvisionRequest(values), key }));
    } catch {
      // validation / conflict problems are shown below; nothing was created
    }
  };

  const restart = () => {
    form.resetFields();
    setRun(null);
    setCurrent(0);
    setKey(newKey());
    provision.reset();
  };

  const finished = run != null || provision.isPending;
  const values = form.getFieldsValue(true) as Partial<WizardValues>;
  const plan = plans.data?.find((p) => p.id === values.planVersionId);

  return (
    <div>
      <PageHeader
        title={t('provision.title')}
        subTitle={t('provision.subTitle')}
        breadcrumb={[{ label: t('catalogue.title'), to: '/platform/tenants' }, { label: t('provision.title') }]}
      />
      {finished ? (
        <Card size="small" title={t('provision.progress')}>
          <ProvisioningSteps run={run} running={provision.isPending} />
          {run && run.status !== 'SUCCEEDED' ? (
            <Space>
              <Button onClick={() => setRun(null)}>{t('provision.backToForm')}</Button>
              <Button onClick={restart}>{t('provision.again')}</Button>
            </Space>
          ) : run ? (
            <Button onClick={restart}>{t('provision.another')}</Button>
          ) : null}
        </Card>
      ) : (
        <Card size="small">
          <Steps size="small" current={current} items={titles.map((title) => ({ title }))} style={{ marginBottom: 24 }} />
          <ConsoleProblem error={provision.error} style={{ marginBottom: 16 }} />
          <Form form={form} layout="vertical" initialValues={initial} style={{ maxWidth: 640 }}>
            {current === 0 ? (
              <>
                <Form.Item name="name" label={t('field.tenantName')} rules={[{ required: true, whitespace: true }]}>
                  <Input maxLength={200} />
                </Form.Item>
                <Form.Item
                  name="slug"
                  label={t('field.slug')}
                  extra={t('provision.slugHint')}
                  rules={[{ required: true }, { pattern: SLUG, message: t('validation.slug') }]}
                >
                  <Input maxLength={42} />
                </Form.Item>
                <Form.Item name="trial" label={t('field.trial')} valuePropName="checked">
                  <Switch />
                </Form.Item>
                <Form.Item name="tier" label={t('field.tier')} extra={t('provision.tierHint')}>
                  <Select
                    style={{ width: 320 }}
                    options={(['SHARED', 'DEDICATED'] as const).map((v) => ({ value: v, label: t(`tier.${v}`) }))}
                  />
                </Form.Item>
                <Space wrap>
                  <Form.Item name="locale" label={t('field.locale')}>
                    <Select style={{ width: 200 }} options={LOCALES.map((l) => ({ value: l, label: t(`locale.${l}`) }))} />
                  </Form.Item>
                  <Form.Item name="timeZone" label={t('field.timeZone')} rules={[{ required: true }]}>
                    <Input style={{ width: 240 }} />
                  </Form.Item>
                </Space>
              </>
            ) : null}
            {current === 1 ? (
              <>
                <Form.Item
                  name="buyerTaxCode"
                  label={t('field.buyerTaxCode')}
                  rules={[{ required: true }, { pattern: MST, message: t('validation.taxCode') }]}
                >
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
              </>
            ) : null}
            {current === 2 ? (
              <>
                <Form.Item name="leCode" label={t('field.leCode')} rules={[{ required: true, whitespace: true }]}>
                  <Input maxLength={30} />
                </Form.Item>
                <Form.Item name="legalNameVi" label={t('field.legalNameVi')} rules={[{ required: true, whitespace: true }]}>
                  <Input />
                </Form.Item>
                <Form.Item name="legalNameEn" label={t('field.legalNameEn')}>
                  <Input />
                </Form.Item>
                <Form.Item
                  name="leTaxCode"
                  label={t('field.leTaxCode')}
                  rules={[{ required: true }, { pattern: MST, message: t('validation.taxCode') }]}
                >
                  <Input maxLength={14} />
                </Form.Item>
                <Form.Item name="adminUnitCode" label={t('field.adminUnitCode')} extra={t('provision.adminUnitHint')}>
                  <Input />
                </Form.Item>
                <Form.Item name="addressLine" label={t('field.addressLine')}>
                  <Input />
                </Form.Item>
              </>
            ) : null}
            {current === 3 ? (
              <>
                <Form.Item name="planVersionId" label={t('field.plan')} rules={[{ required: true }]}>
                  <Select
                    loading={plans.isLoading}
                    options={(plans.data ?? []).map((p) => ({ value: p.id, label: `${p.planCode} v${p.version}` }))}
                  />
                </Form.Item>
                <Space wrap>
                  <Form.Item name="billingCycle" label={t('field.billingCycle')}>
                    <Select style={{ width: 180 }} options={BILLING_CYCLES.map((c) => ({ value: c, label: t(`cycle.${c}`) }))} />
                  </Form.Item>
                  <Form.Item name="startDate" label={t('field.startDate')} rules={[{ required: true }]}>
                    <DatePicker format={DATE_FORMAT} />
                  </Form.Item>
                  <Form.Item name="endDate" label={t('field.endDate')}>
                    <DatePicker format={DATE_FORMAT} />
                  </Form.Item>
                  <Form.Item name="committedSeats" label={t('field.committedSeats')}>
                    <InputNumber min={0} precision={0} style={{ width: 160 }} />
                  </Form.Item>
                </Space>
                <Form.Item name="modules" label={t('field.modules')} extra={t('provision.modulesHint')}>
                  <Checkbox.Group
                    options={MODULE_CODES.map((m) => ({ value: m, label: t(`module.${m}`), disabled: m === 'core' }))}
                  />
                </Form.Item>
              </>
            ) : null}
            {current === 4 ? (
              <>
                <Form.Item name="ownerName" label={t('field.ownerName')} rules={[{ required: true, whitespace: true }]}>
                  <Input />
                </Form.Item>
                <Form.Item name="ownerEmail" label={t('field.ownerEmail')} rules={[{ required: true }, { type: 'email' }]}>
                  <Input />
                </Form.Item>
                <Form.Item name="ownerLocale" label={t('field.locale')}>
                  <Select style={{ width: 200 }} options={LOCALES.map((l) => ({ value: l, label: t(`locale.${l}`) }))} />
                </Form.Item>
              </>
            ) : null}
            {current === 5 ? (
              <Descriptions size="small" column={1} bordered>
                <Descriptions.Item label={t('field.tenantName')}>{`${values.name ?? ''} (${values.slug ?? ''})`}</Descriptions.Item>
                <Descriptions.Item label={t('field.trial')}>{values.trial ? t('common.yes') : t('common.no')}</Descriptions.Item>
                <Descriptions.Item label={t('field.tier')}>
                  {t(`tier.${values.tier ?? 'SHARED'}`)}
                  {values.tier === 'DEDICATED' && values.slug ? ` · ${t('tenant.identityRealm')}: yhrm-t-${values.slug}` : ''}
                </Descriptions.Item>
                <Descriptions.Item label={t('field.buyerName')}>{`${values.buyerName ?? ''} · ${values.buyerTaxCode ?? ''}`}</Descriptions.Item>
                <Descriptions.Item label={t('field.legalNameVi')}>{`${values.legalNameVi ?? ''} · ${values.leTaxCode ?? ''}`}</Descriptions.Item>
                <Descriptions.Item label={t('field.plan')}>{plan ? `${plan.planCode} v${plan.version}` : '—'}</Descriptions.Item>
                <Descriptions.Item label={t('field.contract')}>
                  {`${formatDate(values.startDate?.format(ISO_DATE))} → ${values.endDate ? formatDate(values.endDate.format(ISO_DATE)) : t('common.openEnded')}`}
                </Descriptions.Item>
                <Descriptions.Item label={t('field.modules')}>
                  {(values.modules ?? []).map((m) => t(`module.${m}`)).join(', ')}
                </Descriptions.Item>
                <Descriptions.Item label={t('field.ownerName')}>{`${values.ownerName ?? ''} <${values.ownerEmail ?? ''}>`}</Descriptions.Item>
              </Descriptions>
            ) : null}
          </Form>
          <Space style={{ marginTop: 24 }}>
            {current > 0 ? <Button onClick={() => setCurrent((c) => c - 1)}>{t('action.back')}</Button> : null}
            {current < 5 ? (
              <Button type="primary" onClick={() => void next().catch(() => undefined)}>
                {t('action.next')}
              </Button>
            ) : (
              <Button type="primary" onClick={() => void submit()} loading={provision.isPending}>
                {t('provision.submit')}
              </Button>
            )}
          </Space>
        </Card>
      )}
    </div>
  );
}

const LOCALES = ['vi-VN', 'en-US'];
