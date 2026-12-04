import { Alert, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney } from '@/shared/format';
import type { JournalLine, Unmapped } from './api';
import { GL_NS } from './i18n';

const money = (v: number) => (v ? formatMoney(v) : '');
const short = (id?: string | null) => (id ? id.slice(0, 8) : '');

/** Journal lines with their totals; flags an unbalanced journal. */
export function JournalLines({ lines, totalDebit, totalCredit }: { lines: JournalLine[]; totalDebit: number; totalCredit: number }) {
  const { t } = useTranslation(GL_NS);
  return (
    <Table<JournalLine>
      size="small"
      rowKey="lineNo"
      pagination={false}
      dataSource={lines}
      columns={[
        { title: '#', dataIndex: 'lineNo', width: 50 },
        { title: t('field.account'), dataIndex: 'accountCode', render: (a: string) => <code>{a}</code> },
        { title: t('field.component'), dataIndex: 'componentCode' },
        { title: t('field.description'), dataIndex: 'description' },
        { title: t('field.costCentre'), dataIndex: 'costCentreId', render: (id?: string | null) => <span title={id ?? ''}>{short(id)}</span> },
        { title: t('field.orgUnit'), dataIndex: 'orgUnitId', render: (id?: string | null) => <span title={id ?? ''}>{short(id)}</span> },
        { title: t('field.debit'), dataIndex: 'debit', align: 'right', render: money },
        { title: t('field.credit'), dataIndex: 'credit', align: 'right', render: money },
      ]}
      summary={() => (
        <Table.Summary.Row>
          <Table.Summary.Cell index={0} colSpan={6}>
            <strong>{t('journal.total')}</strong>{' '}
            {totalDebit === totalCredit ? <Tag color="green">{t('journal.balanced')}</Tag> : <Tag color="red">{t('journal.unbalanced')}</Tag>}
          </Table.Summary.Cell>
          <Table.Summary.Cell index={1} align="right">
            <strong>{formatMoney(totalDebit)}</strong>
          </Table.Summary.Cell>
          <Table.Summary.Cell index={2} align="right">
            <strong>{formatMoney(totalCredit)}</strong>
          </Table.Summary.Cell>
        </Table.Summary.Row>
      )}
    />
  );
}

/** Components that post but have no mapping: the journal cannot be exported while any is left. */
export function UnmappedAlert({ items }: { items: Unmapped[] }) {
  const { t } = useTranslation(GL_NS);
  if (items.length === 0) return null;
  return (
    <Alert
      type="error"
      showIcon
      style={{ marginBottom: 12 }}
      message={t('preview.unmapped', { count: items.length })}
      description={
        <ul style={{ margin: 0, paddingLeft: 18 }}>
          {items.map((u) => (
            <li key={`${u.componentCode}-${u.costCategory}`}>
              <Typography.Text code>{u.componentCode}</Typography.Text> · {t(`costCategory.${u.costCategory}`, { defaultValue: u.costCategory })} ·{' '}
              {t('preview.unmappedLine', { lines: u.lines, amount: formatMoney(u.amount) })}
            </li>
          ))}
        </ul>
      }
    />
  );
}
