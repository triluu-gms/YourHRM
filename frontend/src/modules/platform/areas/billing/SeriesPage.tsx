import { useState } from 'react';
import { Button, Form, Input, InputNumber, Switch } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader } from '@/shared/components';
import { useConsoleFeedback } from '../console/common';
import { usePlatformRole } from '../console/session';
import type { SeriesInput, SeriesRow } from './api';
import { BillingRoles } from './common';
import { useSaveSeries, useSeries } from './queries';
import { BILLING_NS } from './i18n';

/** A series is 4-8 of A-Z 0-9 carrying the year's 2 digits after its first letter (`C26TAA`), as `EInvoiceSeriesService`. */
export function seriesMatchesYear(series: string, year: number): boolean {
  return /^[A-Z0-9]{4,8}$/.test(series) && series.substring(1, 3) === String(year % 100).padStart(2, '0');
}

/** E-invoice template / series per seller tax code and year (D-dev1-10); the invoice number always comes from the provider. */
export function SeriesPage() {
  const { t } = useTranslation(BILLING_NS);
  const q = useSeries();
  const save = useSaveSeries();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<SeriesInput>();
  const fb = useConsoleFeedback();
  const submit = async () => {
    let v: SeriesInput;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ ...v, sellerTaxCode: v.sellerTaxCode.trim(), templateNo: v.templateNo.trim(), series: v.series.trim().toUpperCase(), provider: v.provider?.trim() || null });
      fb.done(t('series.saved'));
      setOpen(false);
    } catch {
      // shown in the drawer
    }
  };
  return (
    <div>
      <PageHeader
        title={t('series.title')}
        subTitle={t('series.subTitle')}
        extra={
          canEdit ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
              {t('series.new')}
            </Button>
          ) : null
        }
      />
      <DataTable<SeriesRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('series.sellerTaxCode'), dataIndex: 'sellerTaxCode' },
          { title: t('series.year'), dataIndex: 'year' },
          { title: t('series.templateNo'), dataIndex: 'templateNo' },
          { title: t('series.series'), dataIndex: 'series' },
          { title: t('series.withCode'), dataIndex: 'withTaxAuthorityCode', render: (v: boolean) => (v ? t('common.yes') : t('common.no')) },
          { title: t('series.provider'), dataIndex: 'provider' },
          { title: t('field.active'), dataIndex: 'active', render: (v: boolean) => (v ? t('common.yes') : t('common.no')) },
        ]}
      />
      <FormDrawer open={open} onClose={() => setOpen(false)} title={t('series.new')} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
        <Form<SeriesInput> form={form} layout="vertical" preserve={false} initialValues={{ year: new Date().getFullYear(), templateNo: '1', withTaxAuthorityCode: true }}>
          <Form.Item name="sellerTaxCode" label={t('series.sellerTaxCode')} rules={[{ required: true, pattern: /^\d{10}(-\d{3})?$/, message: t('validation.taxCode') }]}>
            <Input maxLength={14} />
          </Form.Item>
          <Form.Item name="year" label={t('series.year')} rules={[{ required: true, message: t('validation.required') }]}>
            <InputNumber min={2020} max={2100} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="templateNo" label={t('series.templateNo')} rules={[{ required: true, pattern: /^\d{1,2}$/, message: t('series.templateInvalid') }]}>
            <Input maxLength={2} />
          </Form.Item>
          <Form.Item
            name="series"
            label={t('series.series')}
            dependencies={['year']}
            rules={[
              { required: true, whitespace: true, message: t('validation.required') },
              ({ getFieldValue }) => ({
                validator: (_, value: string | undefined) =>
                  !value || seriesMatchesYear(value.trim().toUpperCase(), Number(getFieldValue('year'))) ? Promise.resolve() : Promise.reject(new Error(t('series.invalid'))),
              }),
            ]}
          >
            <Input maxLength={8} placeholder="C26TAA" />
          </Form.Item>
          <Form.Item name="withTaxAuthorityCode" label={t('series.withCode')} valuePropName="checked">
            <Switch />
          </Form.Item>
          <Form.Item name="provider" label={t('series.provider')}>
            <Input maxLength={40} />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
