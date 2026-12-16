import { useState } from 'react';
import { Alert, Button, Drawer, Popconfirm, Select, Space, Table, Typography } from 'antd';
import { CloudUploadOutlined, DeleteOutlined, SendOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, DescriptionList, PageHeader } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { TenantPicker, useConsoleFeedback } from '../console/common';
import { usePlatformRole } from '../console/session';
import { balanceOf, previousInvoice, totalDelta, type InvoiceLine, type InvoiceRow } from './api';
import { BillingProblem, BillingRoles, BillingStatus, money } from './common';
import { useDeleteDraft, useDispatch, useInvoice, useInvoices, useIssueInvoice } from './queries';
import { BILLING_NS } from './i18n';

const STATUSES = ['DRAFT', 'PENDING', 'ISSUED', 'SENT', 'PAID', 'FAILED', 'CANCELLED', 'REPLACED'];

/**
 * Invoices of every tenant (BR-SAAS-014/015, D-dev1-08): a draft is checked against the previous period and approved
 * by a commercial admin; the e-invoice is then issued by the provider in the background (PENDING, retried, FAILED).
 */
export function InvoicesPage() {
  const { t } = useTranslation(BILLING_NS);
  const [tenantId, setTenantId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [open, setOpen] = useState<InvoiceRow | null>(null);
  const q = useInvoices({ tenantId, status, limit: 500 });
  const all = useInvoices({ tenantId, limit: 500 });
  const dispatch = useDispatch();
  const fb = useConsoleFeedback();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const runDispatch = async () => {
    try {
      const r = await dispatch.mutateAsync();
      fb.done(t('invoices.dispatched', { issued: r.issued, failed: r.failed, pending: r.pending }));
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <div>
      <PageHeader
        title={t('invoices.title')}
        subTitle={t('invoices.subTitle')}
        extra={
          canEdit ? (
            <Button icon={<CloudUploadOutlined />} loading={dispatch.isPending} onClick={() => void runDispatch()}>
              {t('invoices.dispatch')}
            </Button>
          ) : null
        }
      />
      <Space style={{ marginBottom: 12 }} wrap>
        <TenantPicker allowClear placeholder={t('field.tenant')} style={{ width: 280 }} value={tenantId} onChange={setTenantId} aria-label={t('field.tenant')} />
        <Select
          allowClear
          placeholder={t('field.status')}
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
        />
      </Space>
      <DataTable<InvoiceRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(r) => ({ onClick: () => setOpen(r), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('field.invoiceNo'), dataIndex: 'invoiceNo' },
          { title: t('field.buyer'), dataIndex: 'buyerName' },
          { title: t('field.period'), key: 'period', render: (_, r) => `${formatDate(r.periodFrom)} – ${formatDate(r.periodTo)}` },
          { title: t('field.kind'), dataIndex: 'kind', render: (k: string) => t(`kind.${k}`, { defaultValue: k }) },
          { title: t('field.total'), dataIndex: 'total', align: 'right', render: money },
          { title: t('field.balance'), key: 'balance', align: 'right', render: (_, r) => money(balanceOf(r)) },
          { title: t('field.dueDate'), dataIndex: 'dueDate', render: formatDate },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
          { title: t('field.einvoice'), key: 'einvoice', render: (_, r) => (r.einvoiceNo ? `${r.einvoiceSeries ?? ''} ${r.einvoiceNo}` : r.einvoiceStatus ?? '') },
        ]}
      />
      <InvoiceDrawer invoice={open} all={all.data ?? []} canEdit={canEdit} onClose={() => setOpen(null)} />
    </div>
  );
}

function InvoiceDrawer({ invoice, all, canEdit, onClose }: { invoice: InvoiceRow | null; all: InvoiceRow[]; canEdit: boolean; onClose: () => void }) {
  const { t } = useTranslation(BILLING_NS);
  const q = useInvoice(invoice?.tenantId, invoice?.id);
  const issue = useIssueInvoice();
  const del = useDeleteDraft();
  const fb = useConsoleFeedback();
  const inv = q.data?.invoice ?? invoice;
  if (!invoice || !inv) return <Drawer open={false} onClose={onClose} />;
  const previous = previousInvoice(inv, all);
  const delta = totalDelta(inv, previous);
  const approve = async () => {
    try {
      const r = await issue.mutateAsync({ tenantId: inv.tenantId, id: inv.id });
      fb.done(r.invoice.status === 'FAILED' ? t('invoices.issueFailed') : t('invoices.issued'));
    } catch {
      // shown in the drawer
    }
  };
  const remove = async () => {
    try {
      await del.mutateAsync({ tenantId: inv.tenantId, id: inv.id });
      fb.done(t('invoices.deleted'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <Drawer open width={760} onClose={onClose} title={`${t('invoices.invoice')} ${inv.invoiceNo}`} destroyOnHidden>
      <BillingProblem error={q.error ?? issue.error ?? del.error} style={{ marginBottom: 12 }} />
      {inv.status === 'DRAFT' ? (
        <Alert
          type={delta && Math.abs(delta.percent ?? 0) >= 20 ? 'warning' : 'info'}
          showIcon
          style={{ marginBottom: 12 }}
          message={
            delta
              ? t('invoices.delta', {
                  previous: previous?.invoiceNo,
                  amount: (delta.amount >= 0 ? '+' : '') + money(delta.amount),
                  percent: delta.percent === null ? '—' : `${delta.percent >= 0 ? '+' : ''}${delta.percent}%`,
                })
              : t('invoices.noPrevious')
          }
        />
      ) : null}
      {inv.warnings ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={inv.warnings} /> : null}
      {inv.einvoiceError ? <Alert type="error" showIcon style={{ marginBottom: 12 }} message={inv.einvoiceError} /> : null}
      <DescriptionList
        column={2}
        size="small"
        items={[
          { label: t('field.buyer'), value: inv.buyerName },
          { label: t('field.taxCode'), value: inv.buyerTaxCode },
          { label: t('field.period'), value: `${formatDate(inv.periodFrom)} – ${formatDate(inv.periodTo)}` },
          { label: t('field.status'), value: <BillingStatus status={inv.status} /> },
          { label: t('field.subtotal'), value: money(inv.subtotal) },
          { label: t('field.vat'), value: money(inv.vat) },
          { label: t('field.total'), value: money(inv.total) },
          { label: t('field.balance'), value: money(q.data?.balance ?? balanceOf(inv)) },
          { label: t('field.vatCategory'), value: inv.vatCategory },
          { label: t('field.dueDate'), value: formatDate(inv.dueDate) },
          { label: t('field.einvoice'), value: inv.einvoiceNo ? `${inv.einvoiceSeries ?? ''} ${inv.einvoiceNo}` : inv.einvoiceStatus },
          { label: t('field.lookupCode'), value: inv.lookupCode },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('invoices.lines')}
      </Typography.Title>
      <Table<InvoiceLine>
        size="small"
        rowKey="lineNo"
        pagination={false}
        loading={q.isLoading}
        dataSource={q.data?.lines ?? []}
        columns={[
          { title: t('field.item'), dataIndex: 'description' },
          { title: t('field.quantity'), dataIndex: 'quantity', align: 'right' },
          { title: t('field.unitPrice'), dataIndex: 'unitPrice', align: 'right', render: money },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: money },
          { title: t('field.vatRate'), dataIndex: 'vatRate', align: 'right' },
        ]}
      />
      {canEdit && inv.status === 'DRAFT' ? (
        <Space style={{ marginTop: 16 }}>
          <Popconfirm title={t('invoices.approveConfirm')} onConfirm={() => void approve()} okText={t('action.confirm')} cancelText={t('action.cancel')}>
            <Button type="primary" icon={<SendOutlined />} loading={issue.isPending}>
              {t('invoices.approve')}
            </Button>
          </Popconfirm>
          <Popconfirm title={t('invoices.deleteConfirm')} onConfirm={() => void remove()} okText={t('action.confirm')} cancelText={t('action.cancel')}>
            <Button danger icon={<DeleteOutlined />} loading={del.isPending}>
              {t('invoices.delete')}
            </Button>
          </Popconfirm>
        </Space>
      ) : null}
    </Drawer>
  );
}
