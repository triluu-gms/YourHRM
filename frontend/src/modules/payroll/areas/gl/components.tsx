import { Alert, Table, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { formatMoney, localizedName } from '@/shared/format';
import { CostCentreName, OrgUnitName, usePayComponents } from '../../common';
import type { JournalLine, Unmapped } from './api';
import { GL_NS } from './i18n';

const money = (v: number) => (v ? formatMoney(v) : '');

/** Journal lines with their totals; flags an unbalanced journal. */
export function JournalLines({ lines, totalDebit, totalCredit }: { lines: JournalLine[]; totalDebit: number; totalCredit: number }) {
  const { t } = useTranslation(GL_NS);
  const componentName = useComponentName();
  return (
    <Table<JournalLine>
      size="small"
      rowKey="lineNo"
      pagination={false}
      dataSource={lines}
      columns={[
        { title: '#', dataIndex: 'lineNo', width: 50 },
        { title: t('field.account'), dataIndex: 'accountCode', render: (a: string) => <code>{a}</code> },
        {
          title: t('field.component'),
          dataIndex: 'componentCode',
          render: (code?: string | null) => (code ? <span title={code}>{componentName(code)}</span> : null),
        },
        {
          title: t('field.description'),
          dataIndex: 'description',
          // the stored description is the component code (GlJournalBuilder): show the component's name instead
          render: (d: string | null | undefined, l) => (d && d !== l.componentCode ? d : l.componentCode ? componentName(l.componentCode) : d),
        },
        { title: t('field.costCentre'), dataIndex: 'costCentreId', render: (id?: string | null) => <CostCentreName id={id} /> },
        { title: t('field.orgUnit'), dataIndex: 'orgUnitId', render: (id?: string | null) => <OrgUnitName id={id} /> },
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
  const componentName = useComponentName();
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
              <span title={u.componentCode}>{componentName(u.componentCode)}</span> · {t(`costCategory.${u.costCategory}`, { defaultValue: u.costCategory })} ·{' '}
              {t('preview.unmappedLine', { lines: u.lines, amount: formatMoney(u.amount) })}
            </li>
          ))}
        </ul>
      }
    />
  );
}

/**
 * Name of a pay component code in the UI language (FE-BUG-019, GL): the tenant's component catalogue first, then the
 * engine's system components (`SystemComponentNames`), else the code.
 */
/** Name of a pay component by its code (catalogue name, else the kernel's system component name, else the code). */
export function useComponentName(): (code: string) => string {
  const { t, i18n } = useTranslation(GL_NS);
  const q = usePayComponents();
  const byCode = new Map((q.data ?? []).map((c) => [c.code, localizedName(c, i18n.language)]));
  return (code) => {
    const name = byCode.get(code);
    if (name && name !== code) return name;
    return t(`systemComponent.${code}`, { defaultValue: code });
  };
}

/** A pay component shown by its name; the code stays in the tooltip. */
export function ComponentName({ code }: { code: string }) {
  const componentName = useComponentName();
  return <span title={code}>{componentName(code)}</span>;
}
