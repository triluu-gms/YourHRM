import { useState } from 'react';
import { Card, DatePicker, Form, Skeleton, Space, Table, Tag, Tooltip } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PageHeader, ProblemAlert } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { EmployeeLabel, OrgUnitSelect } from '../../common';
import type { DayStaffing, TeamAbsence, TeamCalendar } from './api';
import { useMyTeamCalendar, useTeamCalendar } from './queries';
import { NS, OrgUnitName } from './components';

function CalendarView({ data }: { data: TeamCalendar }) {
  const { t } = useTranslation(NS);
  const names = new Map(data.members.map((m) => [m.employmentId, m]));
  return (
    <Space direction="vertical" style={{ width: '100%' }} size="middle">
      <Card size="small" title={t('team.staffing')}>
        <Table<DayStaffing>
          size="small"
          rowKey={(r) => `${r.date}-${r.orgUnitId}`}
          pagination={false}
          dataSource={data.staffing}
          rowClassName={(r) => (r.underMinimum ? 'att-under-minimum' : '')}
          columns={[
            { title: t('field.date'), render: (_, r) => formatDate(r.date) },
            { title: t('field.unit'), render: (_, r) => <OrgUnitName id={r.orgUnitId} /> },
            { title: t('field.scheduled'), dataIndex: 'scheduled' },
            { title: t('field.away'), dataIndex: 'awayApproved' },
            { title: t('field.awayPending'), dataIndex: 'awayPending' },
            { title: t('field.available'), dataIndex: 'available' },
            { title: t('field.minimum'), render: (_, r) => r.minAvailable ?? '—' },
            {
              title: '',
              render: (_, r) =>
                r.underMinimum ? (
                  <Tag color="red">{t('team.under')}</Tag>
                ) : r.underMinimumIfPendingApproved ? (
                  <Tooltip title={t('team.underIfPending')}>
                    <Tag color="gold">{t('team.underIfPending')}</Tag>
                  </Tooltip>
                ) : null,
            },
          ]}
        />
      </Card>
      <Card size="small" title={t('team.absences')}>
        <Table<TeamAbsence>
          size="small"
          rowKey={(r) => `${r.employmentId}-${r.kind}-${r.startDate}-${r.endDate}`}
          pagination={{ pageSize: 20, hideOnSinglePage: true }}
          dataSource={data.absences}
          columns={[
            {
              title: t('field.employee'),
              render: (_, r) => {
                const m = names.get(r.employmentId);
                return <EmployeeLabel id={r.employmentId} employeeNo={m?.employeeNo} employeeName={m?.fullName} />;
              },
            },
            {
              title: t('field.status'),
              render: (_, r) => (
                <Space size={4}>
                  <Tag>{t(`kind.${r.kind}`)}</Tag>
                  {r.typeCode && <Tag>{r.typeCode}</Tag>}
                  {r.status === 'PENDING' && <Tag color="gold">{t('team.pendingTag')}</Tag>}
                </Space>
              ),
            },
            { title: t('field.from'), render: (_, r) => `${formatDate(r.startDate)}${r.startPart === 'FULL' ? '' : ` (${r.startPart})`}` },
            { title: t('field.to'), render: (_, r) => `${formatDate(r.endDate)}${r.endPart === 'FULL' ? '' : ` (${r.endPart})`}` },
          ]}
        />
      </Card>
    </Space>
  );
}

function useRange() {
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().startOf('week'), dayjs().startOf('week').add(13, 'day')]);
  return { range, setRange, from: range[0].format(ISO_DATE), to: range[1].format(ISO_DATE) };
}

/** `/attendance/team-calendar`: managers / HR in scope (BR-ATT-069). */
export function TeamCalendarPage() {
  const { t } = useTranslation(NS);
  const { range, setRange, from, to } = useRange();
  const [orgUnitId, setOrgUnitId] = useState<UUID | undefined>();
  const q = useTeamCalendar(orgUnitId, from, to);
  return (
    <div>
      <PageHeader title={t('team.title')} subTitle={t('team.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={t('team.range')}>
            <DatePicker.RangePicker value={range} format={DATE_FORMAT} allowClear={false} onChange={(v) => v?.[0] && v[1] && setRange([v[0], v[1]])} />
          </Form.Item>
          <Form.Item label={t('field.unit')}>
            <OrgUnitSelect style={{ minWidth: 240 }} value={orgUnitId} onChange={(v) => setOrgUnitId(v ?? undefined)} />
          </Form.Item>
        </Form>
      </Card>
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {q.data && <CalendarView data={q.data} />}
    </div>
  );
}

/** `/attendance/me/team-calendar`: the employee's own team, colleagues shown as "away" (BR-ATT-069). */
export function MyTeamCalendarPage() {
  const { t } = useTranslation(NS);
  const { range, setRange, from, to } = useRange();
  const q = useMyTeamCalendar(from, to);
  return (
    <div>
      <PageHeader title={t('team.title')} subTitle={t('team.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={t('team.range')}>
            <DatePicker.RangePicker value={range} format={DATE_FORMAT} allowClear={false} onChange={(v) => v?.[0] && v[1] && setRange([v[0], v[1]])} />
          </Form.Item>
        </Form>
      </Card>
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {q.data && <CalendarView data={q.data} />}
    </div>
  );
}
