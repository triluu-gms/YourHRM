import { useState } from 'react';
import { Alert, Card, Col, DatePicker, Empty, Form, Row, Skeleton, Space, Statistic, Table, Tag } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PageHeader, ProblemAlert } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { EmployeeLabel, OrgUnitSelect, WorkflowRequestLink } from '../../common';
import { DAY_STATUSES, PENDING_KINDS, type MemberStatus, type PendingView } from './api';
import { useDashboard } from './queries';
import { DayStatusTag, hm, NS, OrgUnitName } from './components';

/** `/attendance/mss`: the manager's team today (BR-ATT-081). */
export function MssDashboardPage() {
  const { t } = useTranslation(NS);
  const [day, setDay] = useState<Dayjs>(dayjs());
  const [orgUnitId, setOrgUnitId] = useState<UUID | undefined>();
  const q = useDashboard(orgUnitId, day.format(ISO_DATE));
  const d = q.data;

  return (
    <div>
      <PageHeader title={t('dashboard.title')} subTitle={t('dashboard.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={t('dashboard.date')}>
            <DatePicker value={day} format={DATE_FORMAT} allowClear={false} onChange={(v) => v && setDay(v)} />
          </Form.Item>
          <Form.Item label={t('field.unit')}>
            <OrgUnitSelect style={{ minWidth: 240 }} value={orgUnitId} onChange={(v) => setOrgUnitId(v ?? undefined)} />
          </Form.Item>
        </Form>
      </Card>
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {d && (
        <Space direction="vertical" style={{ width: '100%' }} size="middle">
          <Row gutter={[12, 12]}>
            {DAY_STATUSES.map((s) => (
              <Col key={s} xs={12} sm={6} lg={3}>
                <Card size="small">
                  <Statistic title={t(`status.${s}`)} value={d.counts[s] ?? 0} />
                </Card>
              </Col>
            ))}
          </Row>
          {(d.otWarnings > 0 || d.otExceeded > 0) && (
            <Alert
              type={d.otExceeded > 0 ? 'error' : 'warning'}
              showIcon
              message={[
                d.otExceeded > 0 ? t('dashboard.otExceeded', { count: d.otExceeded }) : null,
                d.otWarnings > 0 ? t('dashboard.otWarnings', { count: d.otWarnings }) : null,
              ]
                .filter(Boolean)
                .join(' · ')}
            />
          )}
          <Card size="small" title={t('dashboard.members')}>
            {d.members.length === 0 ? (
              <Empty description={t('dashboard.empty')} />
            ) : (
              <Table<MemberStatus>
                size="small"
                rowKey="employmentId"
                pagination={false}
                dataSource={d.members}
                columns={[
                  {
                    title: t('field.employee'),
                    render: (_, r) => <EmployeeLabel id={r.employmentId} employeeNo={r.employeeNo} employeeName={r.fullName} />,
                  },
                  { title: t('field.unit'), render: (_, r) => <OrgUnitName id={r.orgUnitId} /> },
                  {
                    title: t('field.status'),
                    render: (_, r) => (
                      <Space size={4}>
                        <DayStatusTag status={r.status} />
                        {r.leaveTypeCode && <Tag>{r.leaveTypeCode}</Tag>}
                        {/* Dev4 ta-p2-r3 (D-ta-r2-dev4-08): late back from the gap of a SPLIT shift */}
                        {r.lateReturnBlockStart && (
                          <Tag color="orange">
                            {r.lateReturnAt
                              ? t('dashboard.lateReturn', { at: r.lateReturnAt.slice(0, 5), from: r.lateReturnBlockStart.slice(0, 5) })
                              : t('dashboard.notBack', { from: r.lateReturnBlockStart.slice(0, 5) })}
                          </Tag>
                        )}
                      </Space>
                    ),
                  },
                  { title: t('field.firstIn'), render: (_, r) => r.firstIn?.slice(0, 5) ?? '—' },
                  { title: t('field.shiftStart'), render: (_, r) => r.shiftStart?.slice(0, 5) ?? '—' },
                  {
                    title: t('field.ot'),
                    render: (_, r) =>
                      r.otMonthCapMin == null ? '—' : (
                        <Tag color={r.otLevel === 'EXCEEDED' ? 'red' : r.otLevel === 'WARN' ? 'gold' : 'default'}>
                          {hm(r.otMonthMin)} / {hm(r.otMonthCapMin)}
                        </Tag>
                      ),
                  },
                ]}
              />
            )}
          </Card>
          <Card
            size="small"
            title={t('dashboard.pending')}
            extra={
              <Space size={4} wrap>
                {PENDING_KINDS.map((k) => (
                  <Tag key={k}>
                    {t(`kind.${k}`)}: {d.pendingCounts[k] ?? 0}
                  </Tag>
                ))}
              </Space>
            }
          >
            <Table<PendingView>
              size="small"
              rowKey="id"
              pagination={{ pageSize: 10, hideOnSinglePage: true }}
              dataSource={d.pending}
              columns={[
                { title: t('field.employee'), render: (_, r) => <EmployeeLabel id={r.employmentId} /> },
                { title: t('field.status'), render: (_, r) => t(`kind.${r.kind}`) },
                { title: t('field.date'), render: (_, r) => formatDate(r.date) },
                { title: '', render: (_, r) => <WorkflowRequestLink id={r.workflowInstanceId} /> },
              ]}
            />
          </Card>
        </Space>
      )}
    </div>
  );
}
