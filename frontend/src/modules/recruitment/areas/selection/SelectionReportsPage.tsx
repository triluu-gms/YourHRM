import { useState } from 'react';
import { Card, Col, DatePicker, Row, Space, Statistic, Table } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import type { InterviewerRow, Period } from './api';
import { NS, percent } from './components';
import { useInterviewerActivity, useOfferAnalytics } from './queries';

const entries = (m: Record<string, number> | undefined) => Object.entries(m ?? {}).map(([key, count]) => ({ key, count }));

/** R-07 offer analytics and R-08 interviewer activity for a period (default: the last 90 days). */
export function SelectionReportsPage() {
  const { t } = useTranslation(NS);
  const [range, setRange] = useState<[Dayjs | null, Dayjs | null] | null>(null);
  const period: Period = {
    from: range?.[0]?.format('YYYY-MM-DD'),
    to: range?.[1]?.format('YYYY-MM-DD'),
  };
  const offers = useOfferAnalytics(period);
  const activity = useInterviewerActivity(period);
  const o = offers.data;
  const a = activity.data;
  return (
    <>
      <PageHeader
        title={t('reports.title')}
        extra={<DatePicker.RangePicker format="DD/MM/YYYY" value={range} onChange={(v) => setRange(v)} />}
      />
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <Card title={t('reports.offers')} size="small">
          {offers.error ? <ProblemAlert error={offers.error} /> : null}
          <Row gutter={16}>
            <Col span={6}>
              <Statistic title={t('reports.sent')} value={o?.sent ?? 0} />
            </Col>
            <Col span={6}>
              <Statistic
                title={t('reports.acceptanceRate')}
                value={percent(o?.acceptanceRate)}
                suffix={
                  <span style={{ fontSize: 14 }}>
                    {t('reports.applicationsAccepted', { accepted: o?.applicationsAccepted ?? 0, decided: o?.applicationsDecided ?? 0 })}
                  </span>
                }
              />
            </Col>
            <Col span={6}>
              <Statistic
                title={t('reports.renegedRate')}
                value={percent(o?.renegedRate)}
                suffix={<span style={{ fontSize: 14 }}>({o?.applicationsReneged ?? 0})</span>}
              />
            </Col>
            <Col span={6}>
              <Statistic title={t('reports.outOfBand')} value={`${o?.outOfBand ?? 0} (${percent(o?.outOfBandShare)})`} />
            </Col>
          </Row>
          <Row gutter={16} style={{ marginTop: 16 }}>
            <Col span={6}>
              <Statistic title={t('reports.netShare')} value={percent(o?.netShare)} />
            </Col>
          </Row>
          <Row gutter={16} style={{ marginTop: 16 }}>
            {(
              [
                ['reports.byStatus', o?.byStatus],
                ['reports.outcomesByApplication', o?.outcomesByApplication],
                ['reports.declineReasons', o?.declineReasons],
                ['reports.compa', o?.compaRatio],
              ] as const
            ).map(([title, data]) => (
              <Col span={6} key={title}>
                <Table
                  size="small"
                  pagination={false}
                  title={() => t(title)}
                  dataSource={entries(data)}
                  columns={[
                    { dataIndex: 'key', render: (v: string) =>
                        title === 'reports.byStatus' || title === 'reports.outcomesByApplication'
                          ? t(`status.${v}`, { defaultValue: v })
                          : v,
                    },
                    { dataIndex: 'count', align: 'right' },
                  ]}
                />
              </Col>
            ))}
          </Row>
        </Card>
        <Card title={t('reports.interviewers')} size="small">
          <Row gutter={16} style={{ marginBottom: 16 }}>
            <Col span={6}>
              <Statistic title={t('reports.interviews')} value={a?.interviews ?? 0} />
            </Col>
            <Col span={6}>
              <Statistic title={t('reports.expected')} value={a?.scorecardsExpected ?? 0} />
            </Col>
            <Col span={6}>
              <Statistic title={t('reports.onTime')} value={a?.onTime ?? 0} />
            </Col>
            <Col span={6}>
              <Statistic title={t('reports.sla')} value={percent(a?.slaCompliance)} />
            </Col>
          </Row>
          <DataTable<InterviewerRow>
            rowKey="userAccountId"
            data={a?.interviewers}
            isLoading={activity.isLoading}
            error={activity.error}
            columns={[
              { title: t('reports.name'), dataIndex: 'name' },
              { title: t('reports.interviews'), dataIndex: 'interviews', align: 'right' },
              { title: t('reports.submitted'), dataIndex: 'submitted', align: 'right' },
              { title: t('reports.onTime'), dataIndex: 'onTime', align: 'right' },
              { title: t('reports.late'), dataIndex: 'late', align: 'right' },
              { title: t('reports.missing'), dataIndex: 'missing', align: 'right' },
              { title: t('reports.sla'), dataIndex: 'slaCompliance', align: 'right', render: (v: number | null) => percent(v) },
            ]}
          />
        </Card>
      </Space>
    </>
  );
}
