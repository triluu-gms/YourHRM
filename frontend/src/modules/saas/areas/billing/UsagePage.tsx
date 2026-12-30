import { useState } from 'react';
import { Alert, DatePicker } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate, formatNumber } from '@/shared/format';
import type { MetricSummary } from './api';
import { useUsage } from './queries';
import { BILLING_NS } from './i18n';

/** The tenant's metered usage of a month (BR-SAAS-013): billable employees per module, accounts, storage, messages. */
export function UsagePage() {
  const { t } = useTranslation(BILLING_NS);
  const [month, setMonth] = useState(dayjs().format('YYYY-MM'));
  const q = useUsage(month);
  return (
    <div>
      <PageHeader title={t('usage.title')} subTitle={t('usage.subTitle')} />
      <DatePicker
        picker="month"
        allowClear={false}
        aria-label={t('usage.month')}
        value={dayjs(`${month}-01`)}
        format="MM/YYYY"
        onChange={(d) => d && setMonth(d.format('YYYY-MM'))}
        style={{ marginBottom: 12 }}
      />
      {q.data?.frozen ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('usage.frozen')} /> : null}
      <DataTable<MetricSummary>
        rowKey="metric"
        data={q.data?.metrics}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('usage.metric'), dataIndex: 'metric', render: (m: string) => t(`metric.${m}`, { defaultValue: m }) },
          { title: t('usage.value'), key: 'value', align: 'right', render: (_, r) => formatNumber(Number(r.gauge ? r.peak : r.total)) },
          { title: t('usage.kind'), dataIndex: 'gauge', render: (g: boolean) => (g ? t('usage.peak') : t('usage.total')) },
          {
            title: t('usage.byModule'),
            dataIndex: 'byModule',
            render: (b: Record<string, number | string>) =>
              Object.entries(b ?? {})
                .map(([k, v]) => `${k}: ${formatNumber(Number(v))}`)
                .join(', '),
          },
          { title: t('usage.lastMeasured'), dataIndex: 'lastMeasuredOn', render: formatDate },
        ]}
      />
    </div>
  );
}
