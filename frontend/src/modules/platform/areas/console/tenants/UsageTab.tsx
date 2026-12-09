import { useState } from 'react';
import { Button, Card, DatePicker, Space, Tag } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { saveBlob } from '@/shared/api';
import { DataTable, DescriptionList } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import type { ModuleUsage, UsageReport, UsageRow } from '../api';
import { useUsage } from '../queries';
import { ConsoleProblem, num } from '../common';

/** The report's module lines as CSV (UTF-8 with BOM, so Excel opens Vietnamese text correctly). */
export function usageCsv(report: UsageReport, header: string[]): string {
  const esc = (v: unknown) => {
    const s = v === null || v === undefined ? '' : String(v);
    return /[",\n;]/.test(s) ? `"${s.replace(/"/g, '""')}"` : s;
  };
  const lines = [header.map(esc).join(',')];
  for (const m of report.modules) {
    lines.push(
      [report.usageMonth.slice(0, 7), m.module, m.legalEntities, m.billablePersons ?? '', report.committedSeats ?? '', m.billedQuantity ?? '']
        .map(esc)
        .join(','),
    );
  }
  return `\uFEFF${lines.join('\n')}\n`;
}

/**
 * Month-end usage report of a tenant for vendor finance (US-SAAS-011/012, COMMERCIAL_ADMIN): per module the billable
 * persons on the last day summed over legal entities, the committed seats and the quantity to bill
 * (max(committed, billable)); the measured rows below. P1 invoices are issued outside the product.
 */
export function UsageTab({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const [month, setMonth] = useState<Dayjs>(dayjs().subtract(1, 'month').startOf('month'));
  const key = month.format('YYYY-MM');
  const q = useUsage(tenantId, key);
  const report = q.data;

  const download = () => {
    if (!report) return;
    const csv = usageCsv(report, [
      t('usage.month'),
      t('field.module'),
      t('usage.legalEntities'),
      t('usage.billable'),
      t('field.committedSeats'),
      t('usage.billed'),
    ]);
    saveBlob(new Blob([csv], { type: 'text/csv;charset=utf-8' }), `usage-${tenantId.slice(0, 8)}-${key}.csv`);
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Space wrap>
        <DatePicker
          picker="month"
          format="MM/YYYY"
          allowClear={false}
          aria-label={t('usage.month')}
          value={month}
          onChange={(d) => d && setMonth(d.startOf('month'))}
        />
        <Button icon={<DownloadOutlined />} disabled={!report} onClick={download}>
          {t('usage.export')}
        </Button>
      </Space>
      <ConsoleProblem error={q.error} />
      {report ? (
        <Card size="small">
          <DescriptionList
            size="small"
            column={{ xs: 1, md: 3 }}
            items={[
              { label: t('usage.monthEnd'), value: formatDate(report.monthEnd) },
              { label: t('field.plan'), value: report.planCode ? `${report.planCode}${report.planVersion != null ? ` v${report.planVersion}` : ''}` : null },
              { label: t('field.committedSeats'), value: num(report.committedSeats) },
            ]}
          />
        </Card>
      ) : null}
      <DataTable<ModuleUsage>
        rowKey="module"
        data={report?.modules}
        isLoading={q.isLoading}
        columns={[
          { title: t('field.module'), dataIndex: 'module', render: (m: string) => t(`module.${m}`, { defaultValue: m }) },
          { title: t('usage.legalEntities'), dataIndex: 'legalEntities', align: 'right' },
          { title: t('usage.billable'), dataIndex: 'billablePersons', align: 'right', render: (v: number | string | null) => num(v) },
          { title: t('usage.billed'), dataIndex: 'billedQuantity', align: 'right', render: (v: number | string | null) => <strong>{num(v)}</strong> },
        ]}
      />
      {report && report.rows.length > 0 ? (
        <Card size="small" title={t('usage.rows')}>
          <DataTable<UsageRow>
            rowKey={(r) => `${r.metric}-${r.module ?? ''}-${r.legalEntityId ?? ''}-${r.measuredOn}`}
            data={report.rows}
            columns={[
              { title: t('usage.measuredOn'), dataIndex: 'measuredOn', render: (d: string) => formatDate(d) },
              { title: t('usage.metric'), dataIndex: 'metric', render: (m: string) => t(`metric.${m}`, { defaultValue: m }) },
              { title: t('field.module'), dataIndex: 'module', render: (m?: string | null) => (m ? t(`module.${m}`, { defaultValue: m }) : '—') },
              { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: string | null) => id ?? '—' },
              { title: t('usage.quantity'), dataIndex: 'quantity', align: 'right', render: (v: number | string) => num(v) },
              { title: t('usage.frozen'), dataIndex: 'frozen', render: (f: boolean) => (f ? <Tag color="blue">{t('usage.frozenYes')}</Tag> : null) },
            ]}
          />
        </Card>
      ) : null}
    </Space>
  );
}
