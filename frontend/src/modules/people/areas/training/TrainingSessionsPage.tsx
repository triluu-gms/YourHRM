import { useEffect, useState } from 'react';
import { Button, DatePicker, Dropdown, Form, Input, InputNumber, Select, Tag } from 'antd';
import type { Dayjs } from 'dayjs';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, MoneyInput, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { applyFieldErrors, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { SESSION_MOVES, SESSION_STATUSES, type SessionStatus, type SessionView } from './api';
import { useCourses, useCreateSession, useSessions, useSetSessionStatus } from './queries';
import { TRAINING_NS } from './i18n';

const STATUS_COLOR: Record<string, string> = { OPEN: 'blue', IN_PROGRESS: 'gold', COMPLETED: 'green', CANCELLED: 'default' };

/** Training classes (BR-PPL-100): list by status, create a class of a course, move it PLANNED → OPEN → IN_PROGRESS. */
export function TrainingSessionsPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.TRAINING_UPDATE);
  const [status, setStatus] = useState<string | undefined>();
  const query = useSessions(status);
  const move = useSetSessionStatus();
  const [creating, setCreating] = useState(false);

  const doMove = async (s: SessionView, to: SessionStatus) => {
    try {
      await move.mutateAsync({ id: s.id, status: to, version: s.version });
      fb.done(tt('sessions.moved'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={tt('sessions.title')}
        subTitle={tt('sessions.intro')}
        extra={
          <>
            <Select
              allowClear
              style={{ width: 200 }}
              placeholder={tt('sessions.status')}
              value={status}
              onChange={setStatus}
              options={SESSION_STATUSES.map((s) => ({ value: s, label: tt(`statuses.${s}`) }))}
            />
            {canUpdate && (
              <Button type="primary" onClick={() => setCreating(true)}>
                {tt('sessions.new')}
              </Button>
            )}
          </>
        }
      />
      <DataTable<SessionView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: tt('sessions.empty') }}
        columns={[
          {
            title: tt('sessions.code'),
            dataIndex: 'code',
            render: (v: string, s) => (
              <Link to="/people/training-sessions/$sessionId" params={{ sessionId: s.id }}>
                {v}
              </Link>
            ),
          },
          { title: tt('sessions.titleField'), dataIndex: 'title' },
          { title: tt('sessions.course'), key: 'course', render: (_, s) => `${s.courseCode} – ${s.courseName}` },
          { title: tt('sessions.dates'), key: 'dates', render: (_, s) => `${formatDate(s.startDate)} – ${formatDate(s.endDate)}` },
          {
            title: tt('sessions.enrolled'),
            key: 'enrolled',
            align: 'right',
            render: (_, s) => (s.capacity ? `${s.enrolled}/${s.capacity}` : s.enrolled),
          },
          {
            title: tt('sessions.cost'),
            dataIndex: 'costAmount',
            align: 'right',
            render: (v: number | null, s) => (v == null ? '—' : formatMoney(v, s.currencyCode)),
          },
          {
            title: tt('sessions.status'),
            dataIndex: 'status',
            render: (v: string) => <Tag color={STATUS_COLOR[v]}>{tt(`statuses.${v}`)}</Tag>,
          },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, s) =>
              canUpdate && SESSION_MOVES[s.status].length > 0 ? (
                <Dropdown
                  menu={{
                    items: SESSION_MOVES[s.status].map((to) => ({ key: to, label: tt(`statuses.${to}`), danger: to === 'CANCELLED' })),
                    onClick: ({ key }) => void doMove(s, key as SessionStatus),
                  }}
                >
                  <Button type="link" size="small">
                    {tt('sessions.move')}
                  </Button>
                </Dropdown>
              ) : null,
          },
        ]}
      />
      <CreateSessionDrawer open={creating} onClose={() => setCreating(false)} />
    </div>
  );
}

interface SessionForm {
  courseId: string;
  code: string;
  title: string;
  dates: [Dayjs, Dayjs];
  totalHours: number;
  capacity?: number | null;
  costAmount?: number | null;
  enrolmentMode: string;
  minAttendancePct?: number | null;
}

function CreateSessionDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<SessionForm>();
  const create = useCreateSession();
  const courses = useCourses();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    create.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: SessionForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        courseId: v.courseId,
        code: v.code.trim(),
        title: v.title.trim(),
        startDate: toIsoDate(v.dates[0]) as string,
        endDate: toIsoDate(v.dates[1]) as string,
        totalHours: v.totalHours,
        capacity: v.capacity ?? null,
        costAmount: v.costAmount ?? null,
        enrolmentMode: v.enrolmentMode,
        minAttendancePct: v.minAttendancePct ?? null,
      });
      fb.done(tt('sessions.created'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: tt('sessions.required') }];
  return (
    <FormDrawer open={open} onClose={onClose} title={tt('sessions.new')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form form={form} layout="vertical" initialValues={{ enrolmentMode: 'BOTH', minAttendancePct: 80 }}>
        <Form.Item name="courseId" label={tt('sessions.course')} rules={required}>
          <Select
            showSearch
            optionFilterProp="label"
            loading={courses.isLoading}
            options={(courses.data ?? []).map((c) => ({ value: c.id, label: `${c.code} – ${c.name}` }))}
          />
        </Form.Item>
        <Form.Item name="code" label={tt('sessions.code')} rules={[...required, { max: 50 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="title" label={tt('sessions.titleField')} rules={[...required, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="dates" label={tt('sessions.dates')} rules={required}>
          <DatePicker.RangePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="totalHours" label={tt('sessions.hours')} rules={required}>
          <InputNumber min={0.5} step={0.5} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="capacity" label={tt('sessions.capacity')}>
          <InputNumber min={1} precision={0} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="costAmount" label={tt('sessions.cost')}>
          <MoneyInput />
        </Form.Item>
        <Form.Item name="enrolmentMode" label={tt('sessions.mode')} rules={required}>
          <Select options={['NOMINATION', 'SELF_SERVICE', 'BOTH'].map((m) => ({ value: m, label: tt(`modes.${m}`) }))} />
        </Form.Item>
        <Form.Item name="minAttendancePct" label={tt('sessions.minAttendance')}>
          <InputNumber min={0} max={100} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
