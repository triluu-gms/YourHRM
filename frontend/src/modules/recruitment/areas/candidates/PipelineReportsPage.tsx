import { useState } from 'react';
import { Card, Col, DatePicker, Form, Progress, Row, Statistic, Table } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PageHeader, ProblemAlert } from '@/shared/components';
import { DATE_FORMAT, formatNumber, ISO_DATE } from '@/shared/format';
import type { Funnel, RejectionRow, ReportFilter, TimeToFill } from './api';
import { useFunnel, useRejections, useTimeToFill } from './queries';
import { NS, useCodeLabel } from './components';

/**
 * `/recruitment/pipeline-reports`: R-03 funnel by stage and source, R-04 time-to-hire / time-to-fill and time in
 * stage, R-09 rejection reasons by stage. Scoped by the user's `rec.pipeline_report.view` data scope.
 */
export function PipelineReportsPage() {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const filter: ReportFilter = {
    from: range?.[0]?.format(ISO_DATE),
    to: range?.[1]?.format(ISO_DATE),
  };
  const funnel = useFunnel(filter);
  const ttf = useTimeToFill(filter);
  const rejections = useRejections(filter);
  const days = (v: number | null | undefined) => (v == null ? '—' : t('reports.days', { value: formatNumber(v) }));

  return (
    <div>
      <PageHeader title={t('reports.title')} subTitle={t('reports.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={t('reports.period')}>
            <DatePicker.RangePicker format={DATE_FORMAT} value={range} onChange={(v) => setRange(v)} allowEmpty={[true, true]} />
          </Form.Item>
        </Form>
      </Card>
      <Row gutter={[16, 16]}>
        <Col xs={24} lg={12}>
          <Card size="small" title={t('reports.funnel', { count: funnel.data?.applications ?? 0 })} loading={funnel.isLoading}>
            {funnel.error ? <ProblemAlert error={funnel.error} /> : null}
            <Table<Funnel['stages'][number]>
              size="small"
              rowKey="stageType"
              pagination={false}
              dataSource={funnel.data?.stages ?? []}
              columns={[
                { title: t('field.stageType'), dataIndex: 'stageType', render: (v: string) => label('stageType', v) },
                { title: t('reports.reached'), dataIndex: 'reached', align: 'right' },
                {
                  title: t('reports.conversion'),
                  dataIndex: 'conversionPct',
                  render: (v: number | null) => (v == null ? '—' : <Progress percent={v} size="small" style={{ width: 140 }} />),
                },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card size="small" title={t('reports.bySource')} loading={funnel.isLoading}>
            <Table<Funnel['bySource'][number]>
              size="small"
              rowKey="sourceChannel"
              pagination={false}
              dataSource={funnel.data?.bySource ?? []}
              columns={[
                { title: t('field.source'), dataIndex: 'sourceChannel', render: (v: string) => label('source', v) },
                { title: t('field.applications'), dataIndex: 'applications', align: 'right' },
                { title: t('reports.hired'), dataIndex: 'hired', align: 'right' },
                { title: t('reports.hireRate'), dataIndex: 'hireRatePct', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card size="small" title={t('reports.timeToFill')} loading={ttf.isLoading}>
            {ttf.error ? <ProblemAlert error={ttf.error} /> : null}
            <Row gutter={16} style={{ marginBottom: 12 }}>
              <Col span={8}>
                <Statistic title={t('reports.hires')} value={ttf.data?.hires ?? 0} />
              </Col>
              <Col span={8}>
                <Statistic title={t('reports.avgToHire')} value={days(ttf.data?.avgDaysToHire)} />
              </Col>
              <Col span={8}>
                <Statistic title={t('reports.avgToFill')} value={days(ttf.data?.avgDaysToFill)} />
              </Col>
            </Row>
            <Table<TimeToFill['timeInStage'][number]>
              size="small"
              rowKey="stageType"
              pagination={false}
              dataSource={ttf.data?.timeInStage ?? []}
              columns={[
                { title: t('field.stageType'), dataIndex: 'stageType', render: (v: string) => label('stageType', v) },
                { title: t('reports.transitions'), dataIndex: 'transitions', align: 'right' },
                { title: t('reports.avgHours'), dataIndex: 'avgHours', align: 'right', render: (v: number | null) => formatNumber(v) },
              ]}
            />
          </Card>
        </Col>
        <Col xs={24} lg={12}>
          <Card size="small" title={t('reports.rejections')} loading={rejections.isLoading}>
            {rejections.error ? <ProblemAlert error={rejections.error} /> : null}
            <Table<RejectionRow>
              size="small"
              rowKey={(r) => `${r.openingId}-${r.fromStageType}-${r.reasonCode}`}
              pagination={false}
              dataSource={rejections.data ?? []}
              columns={[
                { title: t('field.opening'), dataIndex: 'openingCode' },
                { title: t('reports.fromStage'), dataIndex: 'fromStageType', render: (v: string) => label('stageType', v) },
                { title: t('field.reason'), dataIndex: 'reasonCode' },
                { title: t('reports.count'), dataIndex: 'count', align: 'right' },
              ]}
            />
          </Card>
        </Col>
      </Row>
    </div>
  );
}
