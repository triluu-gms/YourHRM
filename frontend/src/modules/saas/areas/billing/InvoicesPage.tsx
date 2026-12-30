import { useState } from 'react';
import { Button, Card, Drawer, Space, Statistic, Table, Tabs } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { balanceOf, isPayable, type CreditEntry, type InvoiceLine, type InvoiceRow, type PaymentRow } from './api';
import { OverdueBanner } from './Banners';
import { useCredits, useInvoice, useInvoices, usePay, usePayments } from './queries';
import { BILLING_NS } from './i18n';

/** Leaves the SPA for the payment gateway (tests replace it). */
export const browser = { go: (url: string) => window.location.assign(url) };

/**
 * Invoices, online payment, payments and the credit balance of the tenant (BR-SAAS-014/016, D-dev1-14): an
 * overpayment or a negative adjustment is a credit applied to the oldest unpaid invoice.
 */
export function InvoicesPage() {
  const { t } = useTranslation(BILLING_NS);
  return (
    <div>
      <PageHeader title={t('invoices.title')} subTitle={t('invoices.subTitle')} />
      <OverdueBanner />
      <Tabs
        destroyOnHidden
        items={[
          { key: 'invoices', label: t('invoices.tab'), children: <InvoicesTab /> },
          { key: 'payments', label: t('payments.tab'), children: <PaymentsTab /> },
          { key: 'credits', label: t('credits.tab'), children: <CreditsTab /> },
        ]}
      />
    </div>
  );
}

function InvoicesTab() {
  const { t } = useTranslation(BILLING_NS);
  const q = useInvoices();
  const pay = usePay();
  const canPay = usePermission(P.BILLING_UPDATE);
  const [open, setOpen] = useState<UUID | undefined>();
  const startPayment = async (id: UUID) => {
    try {
      const r = await pay.mutateAsync({ id, returnUrl: window.location.href });
      if (r.checkoutUrl) browser.go(r.checkoutUrl);
    } catch {
      // shown above the table
    }
  };
  return (
    <>
      {pay.error ? <ProblemAlert error={pay.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<InvoiceRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.invoiceNo'), dataIndex: 'invoiceNo', render: (n: string, r) => <a onClick={() => setOpen(r.id)}>{n}</a> },
          { title: t('field.period'), key: 'period', render: (_, r) => `${formatDate(r.periodFrom)} – ${formatDate(r.periodTo)}` },
          { title: t('field.total'), dataIndex: 'total', align: 'right', render: (v) => formatMoney(v) },
          { title: t('field.balance'), key: 'balance', align: 'right', render: (_, r) => formatMoney(balanceOf(r)) },
          { title: t('field.dueDate'), dataIndex: 'dueDate', render: formatDate },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`status.${s}`, { defaultValue: s }) }} /> },
          { title: t('field.einvoice'), key: 'einvoice', render: (_, r) => (r.einvoiceNo ? `${r.einvoiceSeries ?? ''} ${r.einvoiceNo}` : '') },
          {
            title: '',
            key: 'pay',
            render: (_, r) =>
              canPay && isPayable(r) ? (
                <Button size="small" type="primary" loading={pay.isPending && pay.variables?.id === r.id} onClick={() => void startPayment(r.id)}>
                  {t('invoices.pay')}
                </Button>
              ) : null,
          },
        ]}
      />
      <InvoiceDrawer id={open} onClose={() => setOpen(undefined)} />
    </>
  );
}

function InvoiceDrawer({ id, onClose }: { id: UUID | undefined; onClose: () => void }) {
  const { t } = useTranslation(BILLING_NS);
  const q = useInvoice(id);
  const v = q.data;
  return (
    <Drawer open={!!id} width={720} onClose={onClose} title={v ? `${t('invoices.invoice')} ${v.invoice.invoiceNo}` : t('invoices.invoice')} destroyOnHidden>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {v ? (
        <>
          <DescriptionList
            column={2}
            size="small"
            items={[
              { label: t('field.period'), value: `${formatDate(v.invoice.periodFrom)} – ${formatDate(v.invoice.periodTo)}` },
              { label: t('field.dueDate'), value: formatDate(v.invoice.dueDate) },
              { label: t('field.subtotal'), value: formatMoney(v.invoice.subtotal) },
              { label: t('field.vat'), value: formatMoney(v.invoice.vat) },
              { label: t('field.total'), value: formatMoney(v.invoice.total) },
              { label: t('field.balance'), value: formatMoney(v.balance) },
              { label: t('field.einvoice'), value: v.invoice.einvoiceNo ? `${v.invoice.einvoiceSeries ?? ''} ${v.invoice.einvoiceNo}` : null },
              { label: t('field.lookupCode'), value: v.invoice.lookupCode },
            ]}
          />
          <Table<InvoiceLine>
            style={{ marginTop: 16 }}
            size="small"
            rowKey="lineNo"
            pagination={false}
            dataSource={v.lines}
            columns={[
              { title: t('field.item'), dataIndex: 'description' },
              { title: t('field.quantity'), dataIndex: 'quantity', align: 'right' },
              { title: t('field.unitPrice'), dataIndex: 'unitPrice', align: 'right', render: (x) => formatMoney(x) },
              { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (x) => formatMoney(x) },
            ]}
          />
        </>
      ) : null}
    </Drawer>
  );
}

function PaymentsTab() {
  const { t } = useTranslation(BILLING_NS);
  const q = usePayments();
  return (
    <DataTable<PaymentRow>
      data={q.data}
      isLoading={q.isLoading}
      error={q.error}
      columns={[
        { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
        { title: t('field.invoiceNo'), dataIndex: 'invoiceNo' },
        { title: t('field.method'), dataIndex: 'method', render: (m: string) => t(`method.${m}`, { defaultValue: m }) },
        { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (x) => formatMoney(x) },
        { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`status.${s}`, { defaultValue: s }) }} /> },
      ]}
    />
  );
}

function CreditsTab() {
  const { t } = useTranslation(BILLING_NS);
  const q = useCredits();
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      <Card size="small">
        <Statistic title={t('credits.balance')} value={formatMoney(q.data?.balance ?? 0)} />
        <div style={{ marginTop: 8, color: 'rgba(0,0,0,0.45)' }}>{t('credits.hint')}</div>
      </Card>
      <DataTable<CreditEntry>
        data={q.data?.entries}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
          { title: t('field.entry'), dataIndex: 'entryType', render: (e: string) => t(`entry.${e}`, { defaultValue: e }) },
          { title: t('field.source'), dataIndex: 'source', render: (s: string | null) => (s ? t(`source.${s}`, { defaultValue: s }) : '') },
          { title: t('field.invoiceNo'), dataIndex: 'invoiceNo' },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (x) => formatMoney(x) },
        ]}
      />
    </Space>
  );
}
