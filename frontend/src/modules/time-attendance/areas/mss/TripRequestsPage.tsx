import { useState } from 'react';
import { Button, Card, DatePicker, Form, Skeleton, Space, Table, Tag } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { EmployeeLabel, WorkflowRequestLink } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import type { TripRow } from './api';
import { useCancelTrip, useTrips } from './queries';
import { NS, ReasonModal, TripStatusTag } from './components';

/** `/attendance/trip-requests`: business trips and WFH in scope (BR-ATT-070); HR cancels an approved one. */
export function TripRequestsPage() {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().startOf('month'), dayjs().endOf('month')]);
  const q = useTrips({ from: range[0].format(ISO_DATE), to: range[1].format(ISO_DATE) });
  const cancel = useCancelTrip();
  const [cancelling, setCancelling] = useState<TripRow | null>(null);

  return (
    <div>
      <PageHeader title={t('trips.title')} subTitle={t('trips.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Form layout="inline">
          <Form.Item label={t('team.range')}>
            <DatePicker.RangePicker value={range} format={DATE_FORMAT} allowClear={false} onChange={(v) => v?.[0] && v[1] && setRange([v[0], v[1]])} />
          </Form.Item>
        </Form>
      </Card>
      <ProblemAlert error={q.error} />
      {q.isLoading && <Skeleton active />}
      {q.data && (
        <Table<TripRow>
          size="small"
          rowKey="id"
          dataSource={q.data}
          pagination={{ pageSize: 20, hideOnSinglePage: true }}
          columns={[
            { title: t('field.employee'), render: (_, r) => <EmployeeLabel id={r.employmentId} /> },
            { title: t('field.status'), render: (_, r) => <Tag>{t(`kind.${r.kind}`)}</Tag> },
            { title: t('field.from'), render: (_, r) => formatDate(r.startDate) },
            { title: t('field.to'), render: (_, r) => formatDate(r.endDate) },
            { title: t('field.days'), dataIndex: 'durationDays' },
            {
              title: t('field.destination'),
              render: (_, r) =>
                r.kind === 'WFH' ? (r.reason ?? '—') : (
                  <Space size={4}>
                    {r.destination}
                    {r.overseas && <Tag color="purple">{t('trips.overseas', { country: r.countryCode })}</Tag>}
                  </Space>
                ),
            },
            { title: '', render: (_, r) => <TripStatusTag status={r.status} /> },
            {
              title: '',
              render: (_, r) => (
                <Space>
                  <WorkflowRequestLink id={r.workflowInstanceId} />
                  {r.status === 'APPROVED' && (
                    <PermissionGate anyOf={P.TRIP_MANAGE}>
                      <Button size="small" danger onClick={() => setCancelling(r)}>
                        {t('trips.cancel')}
                      </Button>
                    </PermissionGate>
                  )}
                </Space>
              ),
            },
          ]}
        />
      )}
      <ReasonModal
        open={!!cancelling}
        title={t('trips.cancelTitle')}
        label={t('field.reason')}
        loading={cancel.isPending}
        onCancel={() => setCancelling(null)}
        onOk={(reason) =>
          cancelling &&
          cancel.mutate(
            { id: cancelling.id, reason },
            {
              onSuccess: () => {
                setCancelling(null);
                feedback.done(t('trips.cancelled'));
              },
              onError: feedback.failed,
            },
          )
        }
      />
    </div>
  );
}
