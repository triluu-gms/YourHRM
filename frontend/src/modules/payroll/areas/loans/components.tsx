import { Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatDate, formatMoney } from '@/shared/format';
import { runMonth } from '../../common';
import type { Instalment, LoanTxn } from './api';
import { LOANS_NS } from './i18n';

const COLOURS: Record<string, string> = {
  DRAFT: 'default',
  PENDING_APPROVAL: 'gold',
  ACTIVE: 'green',
  PAUSED: 'orange',
  SETTLED: 'blue',
  WRITTEN_OFF: 'red',
  CANCELLED: 'default',
  COMPLETED: 'blue',
  SCHEDULED: 'default',
  DEDUCTED: 'green',
  PARTIAL: 'gold',
  SKIPPED: 'orange',
  CARRIED: 'orange',
  WAIVED: 'purple',
};

/** Status of a loan, a deduction order or an instalment. */
export function LoanStatusTag({ status, kind = 'status' }: { status: string; kind?: 'status' | 'orderStatus' | 'instalmentStatus' }) {
  const { t } = useTranslation(LOANS_NS);
  return <Tag color={COLOURS[status] ?? 'default'}>{t(`${kind}.${status}`, { defaultValue: status })}</Tag>;
}

/** The repayment schedule and the movements of a loan (C&B detail and ESS). */
export function LoanSchedule({ schedule, transactions }: { schedule: Instalment[]; transactions: LoanTxn[] }) {
  const { t } = useTranslation(LOANS_NS);
  return (
    <>
      <Typography.Title level={5}>{t('detail.schedule')}</Typography.Title>
      <Table<Instalment>
        size="small"
        rowKey="id"
        pagination={false}
        dataSource={schedule}
        locale={{ emptyText: t('detail.noSchedule') }}
        columns={[
          { title: '#', dataIndex: 'installmentNo', width: 50 },
          { title: t('field.dueMonth'), dataIndex: 'dueMonth', render: (d: string) => runMonth(d) },
          { title: t('field.instalment'), dataIndex: 'principal', align: 'right', render: (v: number) => formatMoney(v) },
          { title: t('field.deducted'), dataIndex: 'deducted', align: 'right', render: (v: number) => formatMoney(v) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <LoanStatusTag status={s} kind="instalmentStatus" /> },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>
        {t('detail.transactions')}
      </Typography.Title>
      <Table<LoanTxn>
        size="small"
        rowKey="id"
        pagination={false}
        dataSource={transactions}
        locale={{ emptyText: t('detail.noTransactions') }}
        columns={[
          { title: t('field.date'), dataIndex: 'date', render: (d: string) => formatDate(d) },
          { title: t('field.txnType'), dataIndex: 'type', render: (x: string) => t(`txnType.${x}`, { defaultValue: x }) },
          { title: t('field.month'), dataIndex: 'periodMonth', render: (d?: string | null) => (d ? runMonth(d) : '') },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: (v: number) => formatMoney(v) },
          { title: t('field.outstandingAfter'), dataIndex: 'outstandingAfter', align: 'right', render: (v: number) => formatMoney(v) },
          { title: t('field.note'), dataIndex: 'note' },
        ]}
      />
    </>
  );
}
