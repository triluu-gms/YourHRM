import { useState } from 'react';
import { Alert, Button, Card, Input, Space, Statistic, Table, Tag, Typography, Upload } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDateTime, formatMoney } from '@/shared/format';
import { PayrollPermissions as P } from '../../permissions';
import type { BankFile, CashPayment, ImportResult, StatusImportRow } from './api';
import { useCashPaid, useCashPayments, useImportStatus, useReconciliation } from './queries';
import { BANK_NS } from './i18n';

/** Statuses of a file whose bank results can be imported and reconciled. */
const SENT_STATES = ['SENT', 'CONFIRMED', 'PARTIALLY_REJECTED'];

/**
 * Bank status import and reconciliation of a sent file (BR-PAY-112): paid / rejected / outstanding against the file
 * total, rejected lines (masked accounts), the cash pay list totals, the imports and the control trail.
 */
export function ReconciliationPanel({ file }: { file: BankFile }) {
  const { t } = useTranslation(BANK_NS);
  const fb = useFeedback();
  const canStatus = usePermission(P.BANKFILE_STATUS);
  const rec = useReconciliation(file.id, canStatus);
  const importStatus = useImportStatus();
  const [result, setResult] = useState<ImportResult | null>(null);
  if (!canStatus) return null;
  const r = rec.data;
  const canImport = file.status === 'SENT' || file.status === 'PARTIALLY_REJECTED';

  const upload = async (f: File) => {
    try {
      const res = await importStatus.mutateAsync({ id: file.id, file: f });
      setResult(res);
      fb.done(t('control.imported', { paid: res.summary.paidCount, rejected: res.summary.rejectedCount }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Card size="small" title={t('control.title')} style={{ marginTop: 16 }}>
      {rec.error ? <ProblemAlert error={rec.error} /> : null}
      {SENT_STATES.includes(file.status) && canImport ? (
        <Space direction="vertical" style={{ width: '100%', marginBottom: 12 }}>
          <Typography.Text type="secondary">{t('control.importHint')}</Typography.Text>
          <Upload
            accept=".csv,text/csv"
            showUploadList={false}
            beforeUpload={(f) => {
              void upload(f as File);
              return false;
            }}
          >
            <Button icon={<UploadOutlined />} loading={importStatus.isPending}>
              {t('control.import')}
            </Button>
          </Upload>
        </Space>
      ) : null}
      {!SENT_STATES.includes(file.status) ? <Alert type="info" showIcon message={t('control.notSent')} style={{ marginBottom: 12 }} /> : null}
      {result ? <ImportRows rows={result.rows} /> : null}
      {r ? (
        <>
          <Space wrap size="large" style={{ marginBottom: 12 }}>
            <Statistic title={t('control.paid')} value={formatMoney(r.byStatus.PAID?.amount ?? 0)} suffix={`(${r.byStatus.PAID?.count ?? 0})`} />
            <Statistic title={t('control.rejected')} value={formatMoney(r.byStatus.REJECTED?.amount ?? 0)} suffix={`(${r.byStatus.REJECTED?.count ?? 0})`} />
            <Statistic title={t('control.outstanding')} value={formatMoney(r.outstandingAmount)} />
            <Statistic title={t('control.cashPending')} value={formatMoney(r.cashPending.amount)} suffix={`(${r.cashPending.count})`} />
            <Statistic title={t('control.cashPaid')} value={formatMoney(r.cashPaid.amount)} suffix={`(${r.cashPaid.count})`} />
          </Space>
          {r.fileSha256 ? (
            <Typography.Paragraph type="secondary" style={{ fontSize: 12 }}>
              {t('field.fileSha256')}: <code>{r.fileSha256}</code>
            </Typography.Paragraph>
          ) : null}
          {r.rejected.length > 0 ? (
            <Table
              size="small"
              rowKey="lineNo"
              pagination={false}
              style={{ marginBottom: 12 }}
              title={() => t('control.rejectedLines')}
              dataSource={r.rejected}
              columns={[
                { title: '#', dataIndex: 'lineNo', width: 60 },
                { title: t('field.employeeNo'), dataIndex: 'employeeNo' },
                { title: t('field.payeeName'), dataIndex: 'payeeName' },
                { title: t('field.accountNo'), dataIndex: 'accountNoMasked' },
                { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
                { title: t('field.reason'), dataIndex: 'rejectReason' },
              ]}
            />
          ) : null}
          <Table
            size="small"
            rowKey="id"
            pagination={false}
            title={() => t('control.trail')}
            dataSource={r.events}
            columns={[
              { title: t('field.occurredAt'), dataIndex: 'occurredAt', render: (d: string) => formatDateTime(d) },
              { title: t('field.action'), dataIndex: 'action', render: (a: string) => <Tag>{t(`action.${a}`, { defaultValue: a })}</Tag> },
              { title: t('field.reason'), dataIndex: 'reason' },
            ]}
          />
        </>
      ) : null}
    </Card>
  );
}

function ImportRows({ rows }: { rows: StatusImportRow[] }) {
  const { t } = useTranslation(BANK_NS);
  const bad = rows.filter((r) => r.matchResult !== 'PAID' && r.matchResult !== 'REJECTED');
  if (bad.length === 0) return null;
  return (
    <Alert
      type="warning"
      showIcon
      style={{ marginBottom: 12 }}
      message={t('control.unmatched', { count: bad.length })}
      description={
        <Table
          size="small"
          rowKey="rowNo"
          pagination={false}
          dataSource={bad}
          columns={[
            { title: t('field.rowNo'), dataIndex: 'rowNo', width: 60 },
            { title: '#', dataIndex: 'lineNo', width: 60 },
            { title: t('field.accountNo'), dataIndex: 'accountNoLast4', render: (x?: string | null) => (x ? `****${x}` : '') },
            { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v?: number | null) => (v == null ? '' : formatMoney(v)) },
            { title: t('field.match'), dataIndex: 'matchResult', render: (m: string) => t(`match.${m}`, { defaultValue: m }) },
          ]}
        />
      }
    />
  );
}

/** The cash pay list of a run (BR-PAY-111): the cash part of each payee, paid against a receipt. */
export function CashPayments({ runId }: { runId: UUID }) {
  const { t } = useTranslation(BANK_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const canView = usePermission(P.PAYMENT_METHOD_VIEW);
  const canPay = usePermission(P.PAYMENT_METHOD_UPDATE);
  const cash = useCashPayments(runId, canView);
  const paid = useCashPaid();
  const [receipts, setReceipts] = useState<Record<UUID, string>>({});
  if (!canView || !cash.data || cash.data.length === 0) return null;
  const total = cash.data.reduce((s, c) => s + c.amount, 0);
  return (
    <Card size="small" title={t('cash.title', { count: cash.data.length, total: formatMoney(total) })} style={{ marginTop: 16 }}>
      <Table<CashPayment>
        size="small"
        rowKey="id"
        pagination={false}
        dataSource={cash.data}
        columns={[
          { title: t('field.employeeNo'), dataIndex: 'employeeNo' },
          { title: t('field.payeeName'), dataIndex: 'payeeName' },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
          { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`cashStatus.${s}`, { defaultValue: s }) }} /> },
          { title: t('field.receiptNo'), dataIndex: 'receiptNo' },
          {
            title: '',
            key: 'pay',
            align: 'right',
            render: (_, c) =>
              canPay && c.status === 'PENDING' ? (
                <Space>
                  <Input
                    size="small"
                    aria-label={t('field.receiptNo')}
                    placeholder={t('field.receiptNo')}
                    style={{ width: 140 }}
                    value={receipts[c.id] ?? ''}
                    onChange={(e) => setReceipts({ ...receipts, [c.id]: e.target.value })}
                  />
                  <ConfirmButton
                    size="small"
                    title={t('cash.paidConfirm')}
                    onConfirm={async () => {
                      try {
                        await paid.mutateAsync({ id: c.id, receiptNo: receipts[c.id]?.trim() || null, version: c.version });
                        fb.done(t('cash.paidDone'));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('cash.markPaid')}
                  </ConfirmButton>
                </Space>
              ) : null,
          },
        ]}
      />
    </Card>
  );
}
