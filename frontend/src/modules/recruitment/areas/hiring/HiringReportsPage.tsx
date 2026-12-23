import { useState } from 'react';
import { Alert, Card, DatePicker, Form, Select, Table } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DescriptionList, PageHeader, ProblemAlert } from '@/shared/components';
import { ISO_DATE } from '@/shared/format';
import { QUALITY_DIMENSIONS, REPORT_CODES, type QualityDimension, type ReportCode } from './api';
import { useReport } from './queries';
import { NS } from './components';

/** `/recruitment/hiring-reports`: R-05, R-06, R-10, R-11 (groups below 5 hidden), R-12, R-13 (by source or
 * recruiter) for a period. */
export function HiringReportsPage() {
  const { t } = useTranslation(NS);
  const [code, setCode] = useState<ReportCode>('source-effectiveness');
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().startOf('year'), dayjs().add(1, 'day')]);
  const from = range[0].format(ISO_DATE);
  const to = range[1].format(ISO_DATE);
  const [dimension, setDimension] = useState<QualityDimension>('source');
  const quality = code === 'quality-of-hire';
  const report = useReport(code, from, to, quality ? dimension : undefined);
  const rows = report.data?.rows ?? [];
  // R-13 by recruiter: the name is shown, the user id only keys the row
  const columns = rows[0] ? Object.keys(rows[0]).filter((c) => c !== 'recruiter_id') : [];

  const cell = (key: string, value: unknown, row: Record<string, unknown>) => {
    if (key === 'count' && row.suppressed === true) return t('reports.suppressed');
    if (key === 'suppressed') return value ? '✓' : '';
    if (key === 'recruiter_name' && row.recruiter_id == null) return t('reports.noRecruiter');
    return value == null ? '' : String(value);
  };

  return (
    <div>
      <PageHeader title={t('reports.title')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={t('reports.report')}>
            <Select<ReportCode>
              aria-label={t('reports.report')}
              style={{ minWidth: 320 }}
              value={code}
              onChange={setCode}
              options={REPORT_CODES.map((c) => ({ value: c, label: t(`report.${c}`) }))}
            />
          </Form.Item>
          {quality ? (
            <Form.Item label={t('reports.dimension')}>
              <Select<QualityDimension>
                aria-label={t('reports.dimension')}
                style={{ minWidth: 180 }}
                value={dimension}
                onChange={setDimension}
                options={QUALITY_DIMENSIONS.map((d) => ({ value: d, label: t(`reports.by.${d}`) }))}
              />
            </Form.Item>
          ) : null}
          <Form.Item label={t('reports.period')}>
            <DatePicker.RangePicker
              value={range}
              allowClear={false}
              onChange={(v) => v && v[0] && v[1] && setRange([v[0], v[1]])}
            />
          </Form.Item>
        </Form>
      </Card>
      {report.error ? <ProblemAlert error={report.error} style={{ marginBottom: 12 }} /> : null}
      {report.data && Object.keys(report.data.totals).length > 0 ? (
        <Card size="small" title={t('reports.totals')} style={{ marginBottom: 16 }}>
          <DescriptionList
            column={3}
            items={Object.entries(report.data.totals).map(([k, v]) => ({ label: k, value: v == null ? '' : String(v) }))}
          />
        </Card>
      ) : null}
      <Table<Record<string, unknown>>
        rowKey={(r) => [r.recruiter_id, ...columns.map((c) => r[c])].map(String).join('|')}
        size="middle"
        loading={report.isLoading}
        dataSource={rows}
        scroll={{ x: 'max-content' }}
        columns={columns.map((c) => ({ title: c, key: c, render: (_: unknown, r: Record<string, unknown>) => cell(c, r[c], r) }))}
      />
      {report.data?.notes.length ? (
        <Alert type="info" showIcon style={{ marginTop: 12 }} message={t('reports.notes')} description={report.data.notes.join(' · ')} />
      ) : null}
    </div>
  );
}
