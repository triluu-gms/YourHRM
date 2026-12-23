import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, InputNumber, Select, Space, Switch, Tag, Typography } from 'antd';
import { DeleteOutlined, EditOutlined, ImportOutlined, PlusOutlined, SearchOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import type { Dayjs } from 'dayjs';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime, ISO_DATE } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import {
  EXCHANGE_RATE_IMPORT_TYPE,
  formatRateValue,
  RATE_TYPES,
  type ExchangeRate,
  type RateFilter,
} from './api';
import { useCreateRate, useCurrencies, useDeleteRate, useExchangeRates, useRateAsOf, useUpdateRate } from './queries';
import { MASTER_DATA_NS } from './i18n';

interface FilterValues {
  from?: string;
  to?: string;
  rateType?: string;
  range?: [Dayjs | null, Dayjs | null] | null;
  tenantOnly?: boolean;
}

function toFilter(v: FilterValues): RateFilter {
  return {
    from: v.from || undefined,
    to: v.to || undefined,
    rateType: v.rateType || undefined,
    dateFrom: v.range?.[0]?.format(ISO_DATE),
    dateTo: v.range?.[1]?.format(ISO_DATE),
    tenantOnly: v.tenantOnly || undefined,
  };
}

/** Currency picker over the master-data currencies (codes are what the API takes). */
function CurrencySelect(props: { value?: string; onChange?: (v: string) => void; allowClear?: boolean; label: string }) {
  const currencies = useCurrencies();
  return (
    <Select<string>
      showSearch
      allowClear={props.allowClear}
      aria-label={props.label}
      style={{ width: 120 }}
      value={props.value}
      onChange={props.onChange}
      options={(currencies.data ?? []).map((c) => ({ value: c.code, label: c.code }))}
    />
  );
}

/**
 * Exchange rates (BR-CORE-088): the platform's reference rates (read-only) and the company's own rates by currency
 * pair, rate type and date, with the "rate on a date" lookup the modules use. Creating, changing and deleting the
 * company's rates needs `core.exchange_rate.update`; bulk loading goes through the Excel import.
 */
export function ExchangeRatesPage() {
  const { t } = useTranslation(MASTER_DATA_NS);
  const fb = useFeedback();
  const canEdit = usePermission(P.EXCHANGE_RATE_UPDATE);
  const canImport = usePermission(P.IMPORT_VIEW);
  const [form] = Form.useForm<FilterValues>();
  const [filter, setFilter] = useState<RateFilter>({});
  const rates = useExchangeRates(filter);
  const remove = useDeleteRate();
  const [editing, setEditing] = useState<ExchangeRate | 'new' | null>(null);
  const typeLabel = (x: string) => t(`rate.type.${x}`, { defaultValue: x });

  const onDelete = async (r: ExchangeRate) => {
    try {
      await remove.mutateAsync(r.id);
      fb.deleted();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('rate.title')}
        subTitle={t('rate.subtitle')}
        breadcrumb={[{ label: t('page.title'), to: '/core/master-data' }, { label: t('rate.title') }]}
        extra={
          <>
            {canImport ? (
              <Link to="/core/imports" search={{ type: EXCHANGE_RATE_IMPORT_TYPE }}>
                <Button icon={<ImportOutlined />}>{t('rate.import')}</Button>
              </Link>
            ) : null}
            {canEdit ? (
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
                {t('rate.create')}
              </Button>
            ) : null}
          </>
        }
      />
      <Typography.Paragraph type="secondary">{t('rate.importHint', { type: EXCHANGE_RATE_IMPORT_TYPE })}</Typography.Paragraph>

      <RateLookup />

      <Form<FilterValues> form={form} layout="inline" onFinish={(v) => setFilter(toFilter(v))} style={{ marginBottom: 12, rowGap: 8 }}>
        <Form.Item name="from" label={t('rate.field.from')}>
          <CurrencySelect allowClear label={t('rate.field.from')} />
        </Form.Item>
        <Form.Item name="to" label={t('rate.field.to')}>
          <CurrencySelect allowClear label={t('rate.field.to')} />
        </Form.Item>
        <Form.Item name="rateType" label={t('rate.field.rateType')}>
          <Select allowClear style={{ width: 200 }} options={RATE_TYPES.map((x) => ({ value: x, label: typeLabel(x) }))} />
        </Form.Item>
        <Form.Item name="range" label={t('rate.field.period')}>
          <DatePicker.RangePicker format={DATE_FORMAT} allowEmpty={[true, true]} />
        </Form.Item>
        <Form.Item name="tenantOnly" label={t('rate.field.tenantOnly')} valuePropName="checked">
          <Switch />
        </Form.Item>
        <Form.Item>
          <Button htmlType="submit" icon={<SearchOutlined />}>
            {t('rate.search')}
          </Button>
        </Form.Item>
      </Form>

      <DataTable<ExchangeRate>
        data={rates.data}
        isLoading={rates.isLoading}
        error={rates.error}
        locale={{ emptyText: t('rate.empty') }}
        columns={[
          { title: t('rate.field.rateDate'), dataIndex: 'rateDate', render: (d: string) => formatDate(d) },
          { title: t('rate.field.pair'), key: 'pair', render: (_, r) => <b>{`${r.fromCurrency}/${r.toCurrency}`}</b> },
          { title: t('rate.field.rateType'), dataIndex: 'rateType', render: (x: string) => typeLabel(x) },
          {
            title: t('rate.field.rate'),
            dataIndex: 'rate',
            align: 'right',
            render: (n: number) => <span style={{ fontVariantNumeric: 'tabular-nums' }}>{formatRateValue(n)}</span>,
          },
          { title: t('rate.field.source'), dataIndex: 'source' },
          {
            title: t('rate.field.origin'),
            dataIndex: 'tenantRate',
            render: (own: boolean) => (own ? <Tag color="blue">{t('rate.tenant')}</Tag> : <Tag>{t('rate.reference')}</Tag>),
          },
          { title: t('rate.field.note'), dataIndex: 'note' },
          { title: t('rate.field.updatedAt'), dataIndex: 'updatedAt', render: (at?: string | null) => formatDateTime(at) },
          {
            key: 'actions',
            render: (_, r) =>
              canEdit && r.tenantRate ? (
                <Space size={4}>
                  <Button
                    size="small"
                    icon={<EditOutlined />}
                    aria-label={t('rate.editLabel', { pair: `${r.fromCurrency}/${r.toCurrency}`, date: formatDate(r.rateDate) })}
                    onClick={() => setEditing(r)}
                  />
                  <ConfirmButton
                    size="small"
                    danger
                    icon={<DeleteOutlined />}
                    title={t('rate.deleteConfirm')}
                    aria-label={t('rate.deleteLabel', { pair: `${r.fromCurrency}/${r.toCurrency}`, date: formatDate(r.rateDate) })}
                    onConfirm={() => onDelete(r)}
                  />
                </Space>
              ) : null,
          },
        ]}
      />
      {editing ? <RateDrawer rate={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

interface LookupValues {
  from: string;
  to: string;
  rateType: string;
  date: Dayjs;
  maxAgeDays?: number | null;
}

/** "Rate on a date": what a module would get for the pair, type and date. */
function RateLookup() {
  const { t } = useTranslation(MASTER_DATA_NS);
  const [form] = Form.useForm<LookupValues>();
  const lookup = useRateAsOf();
  const r = lookup.data;

  const run = (v: LookupValues) =>
    lookup.mutate({
      from: v.from,
      to: v.to,
      rateType: v.rateType,
      date: v.date.format(ISO_DATE),
      maxAgeDays: v.maxAgeDays ?? undefined,
    });

  return (
    <Card size="small" title={t('rate.lookup.title')} style={{ marginBottom: 16 }}>
      <Form<LookupValues>
        form={form}
        layout="inline"
        style={{ rowGap: 8 }}
        initialValues={{ from: 'USD', to: 'VND', rateType: 'SBV_CENTRAL', date: dayjs() }}
        onFinish={run}
      >
        <Form.Item name="from" label={t('rate.field.from')} rules={[{ required: true }]}>
          <CurrencySelect label={t('rate.lookup.from')} />
        </Form.Item>
        <Form.Item name="to" label={t('rate.field.to')} rules={[{ required: true }]}>
          <CurrencySelect label={t('rate.lookup.to')} />
        </Form.Item>
        <Form.Item name="rateType" label={t('rate.field.rateType')} rules={[{ required: true }]}>
          <Select style={{ width: 200 }} options={RATE_TYPES.map((x) => ({ value: x, label: t(`rate.type.${x}`) }))} />
        </Form.Item>
        <Form.Item name="date" label={t('rate.lookup.date')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} allowClear={false} />
        </Form.Item>
        <Form.Item name="maxAgeDays" label={t('rate.lookup.maxAgeDays')}>
          <InputNumber min={0} max={366} precision={0} style={{ width: 90 }} />
        </Form.Item>
        <Form.Item>
          <Button htmlType="submit" loading={lookup.isPending}>
            {t('rate.lookup.run')}
          </Button>
        </Form.Item>
      </Form>
      {lookup.error ? <ProblemAlert error={lookup.error} style={{ marginTop: 12 }} /> : null}
      {r ? (
        <Alert
          style={{ marginTop: 12 }}
          type="info"
          showIcon
          message={t('rate.lookup.result', {
            pair: `${r.fromCurrency}/${r.toCurrency}`,
            rate: formatRateValue(r.rate),
            date: formatDate(r.rateDate),
          })}
          description={
            <Space>
              <span>{t(`rate.type.${r.rateType}`, { defaultValue: r.rateType })}</span>
              {r.source ? <span>· {r.source}</span> : null}
              {r.tenantOverride ? <Tag color="blue">{t('rate.tenant')}</Tag> : <Tag>{t('rate.reference')}</Tag>}
            </Space>
          }
        />
      ) : null}
    </Card>
  );
}

interface RateValues {
  fromCurrency: string;
  toCurrency: string;
  rateType: string;
  rateDate: Dayjs;
  rate: number;
  source?: string;
  note?: string;
}

/** Create a company rate, or change the rate / source / note of an existing one (pair, type and date are fixed). */
function RateDrawer({ rate, onClose }: { rate: ExchangeRate | null; onClose: () => void }) {
  const { t } = useTranslation(MASTER_DATA_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<RateValues>();
  const create = useCreateRate();
  const update = useUpdateRate();
  const mutation = rate ? update : create;

  const submit = async () => {
    // invalid fields are shown on the form itself
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      if (rate) {
        await update.mutateAsync({ id: rate.id, body: { rate: v.rate, source: v.source || null, note: v.note || null } });
        fb.saved();
      } else {
        await create.mutateAsync({
          fromCurrency: v.fromCurrency,
          toCurrency: v.toCurrency,
          rateType: v.rateType,
          rateDate: v.rateDate.format(ISO_DATE),
          rate: v.rate,
          source: v.source || null,
          note: v.note || null,
        });
        fb.created();
      }
      onClose();
    } catch {
      // shown in the drawer by ProblemAlert
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={rate ? t('rate.editTitle') : t('rate.createTitle')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
    >
      <Form<RateValues>
        form={form}
        layout="vertical"
        initialValues={
          rate
            ? {
                fromCurrency: rate.fromCurrency,
                toCurrency: rate.toCurrency,
                rateType: rate.rateType,
                rateDate: dayjs(rate.rateDate),
                rate: rate.rate,
                source: rate.source ?? undefined,
                note: rate.note ?? undefined,
              }
            : { toCurrency: 'VND', rateType: 'SBV_CENTRAL', rateDate: dayjs() }
        }
      >
        <Space wrap>
          <Form.Item name="fromCurrency" label={t('rate.field.from')} rules={[{ required: true, message: t('rate.required') }]}>
            {rate ? <Input disabled style={{ width: 120 }} /> : <CurrencySelect label={t('rate.field.from')} />}
          </Form.Item>
          <Form.Item name="toCurrency" label={t('rate.field.to')} rules={[{ required: true, message: t('rate.required') }]}>
            {rate ? <Input disabled style={{ width: 120 }} /> : <CurrencySelect label={t('rate.field.to')} />}
          </Form.Item>
        </Space>
        <Form.Item name="rateType" label={t('rate.field.rateType')} rules={[{ required: true, message: t('rate.required') }]}>
          <Select
            disabled={!!rate}
            aria-label={t('rate.field.rateType')}
            options={RATE_TYPES.map((x) => ({ value: x, label: t(`rate.type.${x}`) }))}
          />
        </Form.Item>
        <Form.Item name="rateDate" label={t('rate.field.rateDate')} rules={[{ required: true, message: t('rate.required') }]}>
          <DatePicker format={DATE_FORMAT} disabled={!!rate} aria-label={t('rate.field.rateDate')} />
        </Form.Item>
        <Form.Item
          name="rate"
          label={t('rate.field.rate')}
          extra={t('rate.rateHint')}
          rules={[{ required: true, message: t('rate.required') }]}
        >
          <InputNumber<number>
            min={0}
            decimalSeparator=","
            style={{ width: 220 }}
            aria-label={t('rate.field.rate')}
          />
        </Form.Item>
        <Form.Item name="source" label={t('rate.field.source')}>
          <Input maxLength={100} aria-label={t('rate.field.source')} />
        </Form.Item>
        <Form.Item name="note" label={t('rate.field.note')}>
          <Input.TextArea rows={2} maxLength={500} aria-label={t('rate.field.note')} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
