import { useState } from 'react';
import { Button, DatePicker, Form, Input, InputNumber, Popconfirm, Select, Switch, Tabs, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader } from '@/shared/components';
import { formatDate, ISO_DATE } from '@/shared/format';
import { useConsoleFeedback } from '../console/common';
import { usePlatformRole } from '../console/session';
import type { PlanVersion, PriceBook, PromoCode } from './api';
import { BillingProblem, BillingRoles, BillingStatus } from './common';
import { useCreatePromo, usePlans, usePriceBooks, usePromoCodes, usePublishBook, usePublishVersion, useSetPromoActive } from './queries';
import { BILLING_NS } from './i18n';

/** Commercial catalogue (BR-SAAS-006/010): plan versions, price books and promotion codes. */
export function CataloguePage() {
  const { t } = useTranslation(BILLING_NS);
  return (
    <div>
      <PageHeader title={t('catalogue.title')} subTitle={t('catalogue.subTitle')} />
      <Tabs
        destroyOnHidden
        items={[
          { key: 'plans', label: t('catalogue.plans'), children: <PlansTab /> },
          { key: 'books', label: t('catalogue.books'), children: <BooksTab /> },
          { key: 'promos', label: t('catalogue.promos'), children: <PromosTab /> },
        ]}
      />
    </div>
  );
}

function PlansTab() {
  const { t, i18n } = useTranslation(BILLING_NS);
  const q = usePlans();
  const publish = usePublishVersion();
  const fb = useConsoleFeedback();
  const rows = (q.data ?? []).flatMap((p) => p.versions.map((v) => ({ ...v, planName: i18n.language.startsWith('en') ? p.plan.nameEn : p.plan.nameVi })));
  return (
    <>
      <BillingProblem error={publish.error} style={{ marginBottom: 12 }} />
      <DataTable<PlanVersion & { planName: string }>
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.plan'), key: 'plan', render: (_, r) => `${r.planName} (${r.planCode})` },
          { title: t('field.version'), dataIndex: 'version' },
          { title: t('field.modules'), dataIndex: 'modules' },
          { title: t('field.validity'), key: 'validity', render: (_, r) => `${formatDate(r.validFrom)} – ${formatDate(r.validTo) || '…'}` },
          { title: t('field.subscriptions'), dataIndex: 'subscriptions', align: 'right' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) =>
              r.status === 'DRAFT' ? (
                <Popconfirm
                  title={t('catalogue.publishConfirm')}
                  okText={t('action.confirm')}
                  cancelText={t('action.cancel')}
                  onConfirm={() => publish.mutate(r.id, { onSuccess: () => fb.done(t('catalogue.published')) })}
                >
                  <Button size="small">{t('catalogue.publish')}</Button>
                </Popconfirm>
              ) : null,
          },
        ]}
      />
    </>
  );
}

function BooksTab() {
  const { t } = useTranslation(BILLING_NS);
  const q = usePriceBooks();
  const publish = usePublishBook();
  const fb = useConsoleFeedback();
  return (
    <>
      <BillingProblem error={publish.error} style={{ marginBottom: 12 }} />
      <DataTable<PriceBook>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.code'), dataIndex: 'code', render: (c: string, r) => (r.isDefault ? <>{c} <Tag>{t('catalogue.default')}</Tag></> : c) },
          { title: t('field.name'), dataIndex: 'name' },
          {
            title: t('field.vatCategory'),
            key: 'vat',
            render: (_, r) => (r.vatCategory ? `${r.vatCategory}${r.vatRate != null ? ` (${r.vatRate}%)` : ''}` : <Tag color="red">{t('catalogue.vatMissing')}</Tag>),
          },
          { title: t('field.validity'), key: 'validity', render: (_, r) => `${formatDate(r.validFrom)} – ${formatDate(r.validTo) || '…'}` },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) =>
              r.status === 'DRAFT' ? (
                <Popconfirm
                  title={t('catalogue.publishConfirm')}
                  okText={t('action.confirm')}
                  cancelText={t('action.cancel')}
                  onConfirm={() => publish.mutate(r.id, { onSuccess: () => fb.done(t('catalogue.published')) })}
                >
                  <Button size="small">{t('catalogue.publish')}</Button>
                </Popconfirm>
              ) : null,
          },
        ]}
      />
    </>
  );
}

interface PromoForm {
  code: string;
  description?: string;
  discountType: string;
  discountValue: number;
  appliesTo?: string[];
  durationMonths?: number;
  maxRedemptions?: number;
  validFrom: Dayjs;
  validTo?: Dayjs;
  stackable: boolean;
}

const MODULES = ['core', 'hr', 'att', 'pay', 'rec'];

function PromosTab() {
  const { t } = useTranslation(BILLING_NS);
  const q = usePromoCodes();
  const create = useCreatePromo();
  const active = useSetPromoActive();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<PromoForm>();
  const fb = useConsoleFeedback();
  const submit = async () => {
    let v: PromoForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        code: v.code.trim().toUpperCase(),
        description: v.description?.trim() || null,
        discountType: v.discountType,
        discountValue: v.discountValue,
        appliesTo: v.appliesTo ?? [],
        durationMonths: v.durationMonths ?? null,
        maxRedemptions: v.maxRedemptions ?? null,
        validFrom: v.validFrom.format(ISO_DATE),
        validTo: v.validTo ? v.validTo.format(ISO_DATE) : null,
        stackable: v.stackable,
      });
      fb.done(t('catalogue.promoCreated'));
      setOpen(false);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <>
      {canEdit ? (
        <Button type="primary" icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setOpen(true)}>
          {t('catalogue.newPromo')}
        </Button>
      ) : null}
      <BillingProblem error={active.error} style={{ marginBottom: 12 }} />
      <DataTable<PromoCode>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.code'), dataIndex: 'code' },
          {
            title: t('field.discount'),
            key: 'discount',
            render: (_, r) => t(`discount.${r.discountType}`, { value: r.discountValue, defaultValue: `${r.discountType} ${r.discountValue}` }),
          },
          { title: t('field.appliesTo'), dataIndex: 'appliesTo', render: (a: string[]) => (a.length ? a.join(', ') : t('catalogue.allModules')) },
          { title: t('field.stackable'), dataIndex: 'stackable', render: (s: boolean) => (s ? t('common.yes') : t('common.no')) },
          { title: t('field.validity'), key: 'validity', render: (_, r) => `${formatDate(r.validFrom)} – ${formatDate(r.validTo) || '…'}` },
          { title: t('field.redemptions'), key: 'redemptions', align: 'right', render: (_, r) => `${r.redemptions}${r.maxRedemptions ? ` / ${r.maxRedemptions}` : ''}` },
          {
            title: t('field.active'),
            dataIndex: 'active',
            render: (a: boolean, r) => (
              <Switch checked={a} disabled={!canEdit} aria-label={`${t('field.active')} ${r.code}`} onChange={(v) => active.mutate({ code: r.code, active: v })} />
            ),
          },
        ]}
      />
      <FormDrawer open={open} onClose={() => setOpen(false)} title={t('catalogue.newPromo')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
        <Form<PromoForm> form={form} layout="vertical" initialValues={{ discountType: 'PERCENT', stackable: true }}>
          <Form.Item name="code" label={t('field.code')} rules={[{ required: true, whitespace: true, message: t('validation.required') }, { pattern: /^[A-Za-z0-9_-]{3,40}$/, message: t('validation.code') }]}>
            <Input maxLength={40} />
          </Form.Item>
          <Form.Item name="description" label={t('field.description')}>
            <Input maxLength={200} />
          </Form.Item>
          <Form.Item name="discountType" label={t('field.discountType')} rules={[{ required: true }]}>
            <Select options={['PERCENT', 'AMOUNT', 'FREE_MONTHS'].map((d) => ({ value: d, label: t(`discountType.${d}`) }))} />
          </Form.Item>
          <Form.Item name="discountValue" label={t('field.discountValue')} rules={[{ required: true, message: t('validation.required') }]}>
            <InputNumber style={{ width: '100%' }} min={0} />
          </Form.Item>
          <Form.Item name="appliesTo" label={t('field.appliesTo')}>
            <Select mode="multiple" allowClear options={MODULES.map((m) => ({ value: m, label: m }))} />
          </Form.Item>
          <Form.Item name="durationMonths" label={t('field.durationMonths')}>
            <InputNumber style={{ width: '100%' }} min={1} />
          </Form.Item>
          <Form.Item name="maxRedemptions" label={t('field.maxRedemptions')}>
            <InputNumber style={{ width: '100%' }} min={1} />
          </Form.Item>
          <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true, message: t('validation.required') }]}>
            <DatePicker style={{ width: '100%' }} format="DD/MM/YYYY" />
          </Form.Item>
          <Form.Item name="validTo" label={t('field.validTo')}>
            <DatePicker style={{ width: '100%' }} format="DD/MM/YYYY" />
          </Form.Item>
          <Form.Item name="stackable" label={t('field.stackable')} valuePropName="checked" extra={t('catalogue.stackableHint')}>
            <Switch />
          </Form.Item>
        </Form>
      </FormDrawer>
    </>
  );
}
