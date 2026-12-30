import { Button, Card, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import type { BatchView, PendingLine } from './api';
import { useBatches, useDownloadBatch, useExportBatch, usePendingExport } from './queries';
import { EXPENSE_NS } from './i18n';

/** Finance export of approved expense lines routed to FINANCE_EXPORT (BR-PPL-112): pending lines, batches, CSV file. */
export function ExpenseExportPage() {
  const { t } = useTranslation();
  const { t: te } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const pending = usePendingExport();
  const batches = useBatches();
  const exporter = useExportBatch();
  const download = useDownloadBatch();

  const doExport = async () => {
    try {
      const b = await exporter.mutateAsync(null);
      fb.done(te('exports.exported', { batchNo: b.batchNo }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={te('exports.title')}
        subTitle={te('exports.intro')}
        extra={
          <ConfirmButton type="primary" title={te('exports.export')} onConfirm={doExport} disabled={!pending.data?.length}>
            {te('exports.export')}
          </ConfirmButton>
        }
      />
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <DataTable<PendingLine>
          data={pending.data}
          isLoading={pending.isLoading}
          error={pending.error}
          rowKey="lineId"
          locale={{ emptyText: te('exports.empty') }}
          columns={[
            { title: te('claims.no'), dataIndex: 'claimNo' },
            { title: te('common.employee'), key: 'emp', render: (_, l) => `${l.employeeNo} – ${l.employeeName}` },
            { title: te('exports.date'), dataIndex: 'expenseDate', render: (v: string) => formatDate(v) },
            { title: te('exports.type'), dataIndex: 'expenseTypeCode' },
            { title: te('exports.gl'), dataIndex: 'glAccountCode', render: (v: string | null) => v ?? '—' },
            { title: te('exports.invoice'), dataIndex: 'invoiceNo', render: (v: string | null) => v ?? '—' },
            { title: te('exports.seller'), dataIndex: 'sellerTaxCode', render: (v: string | null) => v ?? '—' },
            { title: te('common.amount'), key: 'amount', align: 'right', render: (_, l) => formatMoney(l.reimbursedAmount, l.currencyCode) },
          ]}
        />
        <Card title={te('exports.batches')}>
          <DataTable<BatchView>
            data={batches.data}
            isLoading={batches.isLoading}
            error={batches.error}
            locale={{ emptyText: te('exports.batchesEmpty') }}
            columns={[
              { title: te('exports.batchNo'), dataIndex: 'batchNo' },
              { title: te('exports.count'), dataIndex: 'lineCount', align: 'right' },
              { title: te('common.amount'), key: 'total', align: 'right', render: (_, b) => formatMoney(b.totalAmount, b.currencyCode) },
              { title: te('exports.exportedAt'), dataIndex: 'exportedAt', render: (v: string) => formatDateTime(v) },
              {
                title: t('field.actions'),
                key: 'actions',
                render: (_, b) => (
                  <Button type="link" size="small" onClick={() => download.mutate(b, { onError: (e) => fb.failed(e) })}>
                    {te('exports.download')}
                  </Button>
                ),
              },
            ]}
          />
        </Card>
      </Space>
    </div>
  );
}
