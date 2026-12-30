import { useEffect, useState } from 'react';
import { Alert, Button, DatePicker, Descriptions, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { CheckOutlined, CloseOutlined, EnvironmentOutlined } from '@ant-design/icons';
import { useMutation } from '@tanstack/react-query';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback, usePaging } from '@/shared/components';
import { DATE_FORMAT, formatDateTime, ISO_DATE } from '@/shared/format';
import { EmployeeLabel } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import { checkInApi, type CheckInView } from './api';
import { useCheckIns, useDecideCheckIn } from './queries';
import { outcomeColor } from './MyCheckInPage';
import { CAPTURE_NS } from './i18n';

/**
 * Review of mobile / web check-ins held for review (BR-ATT-023/024, NFR-ATT-009): accept (the punch counts) or reject
 * with a note (the punch is ignored). The GPS position / IP is shown only on request to holders of the sensitive
 * permission and every view is audited (NFR-ATT-008).
 */
export function CheckInReviewPage() {
  const { t } = useTranslation(CAPTURE_NS);
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().subtract(7, 'day'), dayjs()]);
  const [status, setStatus] = useState<string | undefined>('PENDING');
  const [rejecting, setRejecting] = useState<CheckInView | null>(null);
  const [locating, setLocating] = useState<CheckInView | null>(null);
  const paging = usePaging(100);
  const canSeeLocation = usePermission(P.CAPTURE_SENSITIVE_VIEW);
  const decide = useDecideCheckIn();
  const fb = useFeedback();

  const q = useCheckIns({
    from: range[0].format(ISO_DATE),
    to: range[1].format(ISO_DATE),
    reviewStatus: status,
    limit: paging.size,
    offset: paging.page * paging.size,
  });
  const reasons = (r: string[]) => r.map((x) => t(`reason.${x}`, { defaultValue: x })).join(', ');

  const accept = async (c: CheckInView) => {
    try {
      await decide.mutateAsync({ id: c.id, approve: true });
      fb.done(t('reviewPage.decided'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('reviewPage.title')} subTitle={t('reviewPage.subtitle')} />
      <Space wrap style={{ marginBottom: 12 }}>
        <DatePicker.RangePicker
          aria-label={t('field.range')}
          format={DATE_FORMAT}
          allowClear={false}
          value={range}
          onChange={(v) => {
            if (v?.[0] && v[1]) {
              setRange([v[0], v[1]]);
              paging.reset();
            }
          }}
        />
        <Select
          aria-label={t('reviewPage.status')}
          style={{ width: 200 }}
          allowClear
          value={status}
          onChange={(v) => {
            setStatus(v);
            paging.reset();
          }}
          options={['PENDING', 'APPROVED', 'REJECTED'].map((s) => ({ value: s, label: t(`review.${s}`) }))}
        />
      </Space>

      <DataTable<CheckInView>
        rowKey="id"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('reviewPage.empty') }}
        paging={{ ...paging, hasMore: (q.data?.length ?? 0) >= paging.size }}
        columns={[
          { title: t('me.time'), dataIndex: 'capturedAt', render: (v: string) => formatDateTime(v) },
          { title: t('reviewPage.employee'), dataIndex: 'employmentId', render: (v: string) => <EmployeeLabel id={v} /> },
          { title: t('me.channel'), dataIndex: 'channel', render: (v: string) => t(`channel.${v}`) },
          { title: t('me.direction'), dataIndex: 'direction', render: (v: string) => t(`direction.${v}`) },
          { title: t('me.reasons'), dataIndex: 'reasons', render: (v: string[]) => reasons(v) },
          { title: t('reviewPage.distance'), dataIndex: 'distanceM', align: 'right' },
          {
            title: t('reviewPage.flags'),
            dataIndex: 'integrityFlags',
            render: (v: string[]) => v.map((f) => <Tag key={f}>{f}</Tag>),
          },
          {
            title: t('reviewPage.status'),
            key: 'status',
            render: (_, c) => (
              <Tag color={outcomeColor(c.outcome)}>{c.reviewStatus ? t(`review.${c.reviewStatus}`) : t(`outcome.${c.outcome}`)}</Tag>
            ),
          },
          {
            key: 'actions',
            render: (_, c) => (
              <Space>
                {c.reviewStatus === 'PENDING' ? (
                  <>
                    <Button size="small" type="primary" icon={<CheckOutlined />} loading={decide.isPending} onClick={() => void accept(c)}>
                      {t('reviewPage.approve')}
                    </Button>
                    <Button size="small" danger icon={<CloseOutlined />} onClick={() => setRejecting(c)}>
                      {t('reviewPage.reject')}
                    </Button>
                  </>
                ) : null}
                {canSeeLocation ? (
                  <Button size="small" icon={<EnvironmentOutlined />} onClick={() => setLocating(c)}>
                    {t('reviewPage.showLocation')}
                  </Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {rejecting ? <RejectModal checkIn={rejecting} onClose={() => setRejecting(null)} /> : null}
      {locating ? <LocationModal checkIn={locating} onClose={() => setLocating(null)} /> : null}
    </div>
  );
}

function RejectModal({ checkIn, onClose }: { checkIn: CheckInView; onClose: () => void }) {
  const { t } = useTranslation(CAPTURE_NS);
  const { t: tc } = useTranslation();
  const [note, setNote] = useState('');
  const decide = useDecideCheckIn();
  const fb = useFeedback();
  const submit = async () => {
    try {
      await decide.mutateAsync({ id: checkIn.id, approve: false, note: note.trim() });
      fb.done(t('reviewPage.decided'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={t('reviewPage.rejectTitle')}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={t('reviewPage.reject')}
      cancelText={tc('action.cancel')}
      okButtonProps={{ danger: true, disabled: !note.trim(), loading: decide.isPending }}
      destroyOnHidden
    >
      {decide.error ? <ProblemAlert error={decide.error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph type="secondary">{t('reviewPage.noteRequired')}</Typography.Paragraph>
      <Input.TextArea aria-label={t('field.note')} rows={3} maxLength={1000} value={note} onChange={(e) => setNote(e.target.value)} />
    </Modal>
  );
}

/** Loads the sealed values only when opened: the read is audited server-side. */
function LocationModal({ checkIn, onClose }: { checkIn: CheckInView; onClose: () => void }) {
  const { t } = useTranslation(CAPTURE_NS);
  const read = useMutation({ mutationFn: () => checkInApi.sensitive(checkIn.id) });
  const { mutate } = read;
  useEffect(() => mutate(), [mutate]);
  const s = read.data;
  const empty = s && (s.purged || s.latitude == null) && !s.ip;
  return (
    <Modal open title={t('reviewPage.locationTitle')} onCancel={onClose} footer={null} destroyOnHidden>
      <Alert type="info" showIcon message={t('reviewPage.locationAudit')} style={{ marginBottom: 12 }} />
      {read.error ? <ProblemAlert error={read.error} /> : null}
      {empty ? <Alert type="warning" message={t('reviewPage.purged')} /> : null}
      {s && !empty ? (
        <Descriptions column={1} size="small" bordered>
          <Descriptions.Item label={t('reviewPage.latLng')}>
            {s.latitude != null ? `${s.latitude}, ${s.longitude}` : '—'}
          </Descriptions.Item>
          <Descriptions.Item label={t('reviewPage.accuracy')}>{s.accuracyM ?? '—'}</Descriptions.Item>
          <Descriptions.Item label={t('reviewPage.ip')}>{s.ip ?? '—'}</Descriptions.Item>
        </Descriptions>
      ) : null}
    </Modal>
  );
}
