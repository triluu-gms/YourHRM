import { useEffect, useState } from 'react';
import { Button, Checkbox, DatePicker, Dropdown, Form, Input, InputNumber, Modal, Select, Space, Table, Tag } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { applyFieldErrors, EmployeeSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { ENROLMENT_MODES, SESSION_MOVES, type EnrolmentView, type SessionStatus, type SessionView } from './api';
import {
  useCompleteSession,
  useEnrolments,
  useNominate,
  useRecordAttendance,
  useRecordResults,
  useSession,
  useSetSessionStatus,
  useUpdateSession,
  useWithdrawEnrolment,
} from './queries';
import { TRAINING_NS } from './i18n';

const STATUS_COLOR: Record<string, string> = {
  OPEN: 'blue',
  IN_PROGRESS: 'gold',
  COMPLETED: 'green',
  CANCELLED: 'default',
  ENROLLED: 'blue',
  PENDING_APPROVAL: 'gold',
  FAILED: 'red',
  REJECTED: 'red',
  WITHDRAWN: 'default',
};
const LIVE = ['PENDING_APPROVAL', 'ENROLLED'];

/**
 * One training class (BR-PPL-100): details and edit while planned / open, status moves, nominating employees,
 * withdrawing an enrolment, attendance per class day, results, and the completion that writes training records
 * and certificates.
 */
export function TrainingSessionDetailPage({ sessionId }: { sessionId: UUID }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.TRAINING_UPDATE);
  const q = useSession(sessionId);
  const enrolments = useEnrolments(sessionId);
  const move = useSetSessionStatus();
  const complete = useCompleteSession();
  const withdraw = useWithdrawEnrolment();
  const [drawer, setDrawer] = useState<'edit' | 'nominate' | 'attendance' | 'results' | null>(null);
  const s = q.data;

  if (q.error) return <ProblemAlert error={q.error} />;
  if (!s) return null;
  const running = s.status === 'OPEN' || s.status === 'IN_PROGRESS';
  const enrolled = (enrolments.data ?? []).filter((e) => e.status === 'ENROLLED');

  const run = async (fn: () => Promise<unknown>, msg: string) => {
    try {
      await fn();
      fb.done(msg);
    } catch (e) {
      fb.failed(e);
    }
  };
  const doComplete = async () => {
    try {
      const r = await complete.mutateAsync({ id: s.id, version: s.version });
      fb.done(tt('detail.completed', { passed: r.passed, failed: r.failed, certificates: r.certificates }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={`${s.code} – ${s.title}`}
        breadcrumb={[{ label: tt('sessions.title'), to: '/people/training-sessions' }, { label: s.code }]}
        extra={
          canUpdate ? (
            <Space>
              {(s.status === 'PLANNED' || s.status === 'OPEN') && <Button onClick={() => setDrawer('edit')}>{t('action.edit')}</Button>}
              {SESSION_MOVES[s.status].length > 0 && (
                <Dropdown
                  menu={{
                    items: SESSION_MOVES[s.status].map((to) => ({ key: to, label: tt(`statuses.${to}`), danger: to === 'CANCELLED' })),
                    onClick: ({ key }) => void run(() => move.mutateAsync({ id: s.id, status: key as SessionStatus, version: s.version }), tt('sessions.moved')),
                  }}
                >
                  <Button>{tt('sessions.move')}</Button>
                </Dropdown>
              )}
              {running && (
                <ConfirmButton type="primary" title={tt('detail.completeConfirm')} onConfirm={doComplete}>
                  {tt('detail.complete')}
                </ConfirmButton>
              )}
            </Space>
          ) : null
        }
      />
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: tt('sessions.course'), value: `${s.courseCode} – ${s.courseName}` },
          { label: tt('sessions.status'), value: <Tag color={STATUS_COLOR[s.status]}>{tt(`statuses.${s.status}`)}</Tag> },
          { label: tt('sessions.dates'), value: `${formatDate(s.startDate)} – ${formatDate(s.endDate)}` },
          { label: tt('sessions.hours'), value: s.totalHours },
          { label: tt('sessions.enrolled'), value: s.capacity ? `${s.enrolled}/${s.capacity}` : s.enrolled },
          { label: tt('sessions.mode'), value: tt(`modes.${s.enrolmentMode}`, { defaultValue: s.enrolmentMode }) },
          { label: tt('sessions.minAttendance'), value: s.minAttendancePct },
          { label: tt('sessions.cost'), value: s.costAmount == null ? null : formatMoney(s.costAmount, s.currencyCode) },
          { label: tt('detail.trainer'), value: s.trainerName, hideEmpty: true },
          { label: tt('detail.location'), value: s.locationText, hideEmpty: true },
          { label: tt('courses.provider'), value: s.provider, hideEmpty: true },
        ]}
      />
      {canUpdate && (
        <Space style={{ marginBottom: 12 }}>
          {(s.status === 'PLANNED' || s.status === 'OPEN') && s.enrolmentMode !== 'SELF_SERVICE' && (
            <Button type="primary" onClick={() => setDrawer('nominate')}>
              {tt('detail.nominate')}
            </Button>
          )}
          {running && enrolled.length > 0 && <Button onClick={() => setDrawer('attendance')}>{tt('detail.recordAttendance')}</Button>}
          {running && enrolled.length > 0 && <Button onClick={() => setDrawer('results')}>{tt('detail.recordResults')}</Button>}
        </Space>
      )}
      <DataTable<EnrolmentView>
        data={enrolments.data}
        isLoading={enrolments.isLoading}
        error={enrolments.error}
        locale={{ emptyText: tt('detail.noEnrolments') }}
        columns={[
          { title: tt('detail.employeeNo'), dataIndex: 'employeeNo' },
          { title: tt('detail.employee'), dataIndex: 'employeeName' },
          { title: tt('detail.source'), dataIndex: 'source', render: (v: string) => tt(`sources.${v}`, { defaultValue: v }) },
          { title: tt('sessions.status'), dataIndex: 'status', render: (v: string) => <Tag color={STATUS_COLOR[v]}>{tt(`statuses.${v}`, { defaultValue: v })}</Tag> },
          { title: tt('detail.attendedHours'), dataIndex: 'attendedHours', align: 'right', render: (v: number | null) => v ?? '—' },
          { title: tt('mine.attendance'), dataIndex: 'attendancePct', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
          { title: tt('mine.result'), dataIndex: 'resultCode', render: (v: string | null) => (v ? tt(`results.${v}`, { defaultValue: v }) : '—') },
          { title: tt('detail.score'), dataIndex: 'score', align: 'right', render: (v: number | null) => v ?? '—' },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, e) =>
              canUpdate && LIVE.includes(e.status) && (s.status === 'PLANNED' || s.status === 'OPEN') ? (
                <ConfirmButton type="link" size="small" title={tt('detail.withdrawConfirm')} onConfirm={() => run(() => withdraw.mutateAsync(e.id), tt('mine.withdrawn'))}>
                  {tt('mine.withdraw')}
                </ConfirmButton>
              ) : null,
          },
        ]}
      />
      <EditSessionDrawer session={s} open={drawer === 'edit'} onClose={() => setDrawer(null)} />
      <NominateModal session={s} open={drawer === 'nominate'} onClose={() => setDrawer(null)} />
      <AttendanceModal session={s} enrolled={enrolled} open={drawer === 'attendance'} onClose={() => setDrawer(null)} />
      <ResultsModal session={s} enrolled={enrolled} open={drawer === 'results'} onClose={() => setDrawer(null)} />
    </div>
  );
}

function NominateModal({ session, open, onClose }: { session: SessionView; open: boolean; onClose: () => void }) {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const nominate = useNominate();
  const [ids, setIds] = useState<UUID[]>([]);

  const submit = async () => {
    try {
      const r = await nominate.mutateAsync({ id: session.id, employmentIds: ids });
      fb.done(tt('detail.nominated', { count: r.length }));
      setIds([]);
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Modal open={open} title={tt('detail.nominate')} onOk={() => void submit()} okButtonProps={{ disabled: ids.length === 0 }} confirmLoading={nominate.isPending} onCancel={onClose}>
      <EmployeeSelect
        mode="multiple"
        aria-label={tt('detail.employee')}
        legalEntityId={session.legalEntityId}
        style={{ width: '100%' }}
        value={ids as unknown as UUID}
        onChange={(v) => setIds((v as unknown as UUID[]) ?? [])}
      />
    </Modal>
  );
}

interface AttendanceForm {
  date: Dayjs;
  lines: { enrolmentId: UUID; present: boolean; hours?: number | null }[];
}

function AttendanceModal({ session, enrolled, open, onClose }: { session: SessionView; enrolled: EnrolmentView[]; open: boolean; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AttendanceForm>();
  const record = useRecordAttendance();
  const days = Math.max(1, dayjs(session.endDate).diff(dayjs(session.startDate), 'day') + 1);
  const perDay = Math.round((session.totalHours / days) * 100) / 100;

  useEffect(() => {
    if (!open) return;
    const today = dayjs();
    const date = today.isBefore(session.startDate) || today.isAfter(session.endDate) ? dayjs(session.startDate) : today.startOf('day');
    form.setFieldsValue({ date, lines: enrolled.map((e) => ({ enrolmentId: e.id, present: true, hours: perDay })) });
    record.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the modal (re)opens
  }, [open, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const all = (form.getFieldsValue(true) as AttendanceForm).lines;
    try {
      await record.mutateAsync({
        id: session.id,
        lines: all.map((l) => ({ enrolmentId: l.enrolmentId, date: toIsoDate(v.date) as string, present: !!l.present, hours: l.present ? (l.hours ?? 0) : 0 })),
      });
      fb.done(tt('detail.attendanceSaved'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  return (
    <Modal open={open} width={720} title={tt('detail.recordAttendance')} onOk={() => void submit()} okText={t('action.save')} confirmLoading={record.isPending} onCancel={onClose}>
      {record.error ? <ProblemAlert error={record.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="date" label={tt('detail.attendanceDate')} rules={[{ required: true, message: tt('sessions.required') }]}>
          <DatePicker
            format={DATE_FORMAT}
            disabledDate={(d) => d.isBefore(session.startDate, 'day') || d.isAfter(session.endDate, 'day')}
          />
        </Form.Item>
        <Form.List name="lines">
          {(fields) => (
            <Table
              size="small"
              pagination={false}
              rowKey="key"
              dataSource={fields}
              columns={[
                { title: tt('detail.employee'), key: 'e', render: (_, f) => `${enrolled[f.name]?.employeeNo ?? ''} – ${enrolled[f.name]?.employeeName ?? ''}` },
                {
                  title: tt('detail.present'),
                  key: 'p',
                  render: (_, f) => (
                    <Form.Item name={[f.name, 'present']} valuePropName="checked" noStyle>
                      <Checkbox aria-label={`${tt('detail.present')} ${enrolled[f.name]?.employeeNo ?? ''}`} />
                    </Form.Item>
                  ),
                },
                {
                  title: tt('sessions.hours'),
                  key: 'h',
                  render: (_, f) => (
                    <Form.Item name={[f.name, 'hours']} noStyle>
                      <InputNumber aria-label={`${tt('sessions.hours')} ${enrolled[f.name]?.employeeNo ?? ''}`} min={0} max={24} step={0.5} />
                    </Form.Item>
                  ),
                },
              ]}
            />
          )}
        </Form.List>
      </Form>
    </Modal>
  );
}

interface ResultsForm {
  lines: { enrolmentId: UUID; resultCode?: 'PASS' | 'FAIL' | null; score?: number | null; note?: string }[];
}

function ResultsModal({ session, enrolled, open, onClose }: { session: SessionView; enrolled: EnrolmentView[]; open: boolean; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ResultsForm>();
  const record = useRecordResults();

  useEffect(() => {
    if (!open) return;
    form.setFieldsValue({
      lines: enrolled.map((e) => ({ enrolmentId: e.id, resultCode: (e.resultCode as 'PASS' | 'FAIL' | null) ?? null, score: e.score ?? null, note: e.note ?? undefined })),
    });
    record.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the modal (re)opens
  }, [open, form]);

  const submit = async () => {
    const all = (form.getFieldsValue(true) as ResultsForm).lines;
    try {
      await record.mutateAsync({
        id: session.id,
        lines: all.map((l) => ({ enrolmentId: l.enrolmentId, resultCode: l.resultCode ?? null, score: l.score ?? null, note: l.note?.trim() || null })),
      });
      fb.done(tt('detail.resultsSaved'));
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Modal open={open} width={820} title={tt('detail.recordResults')} onOk={() => void submit()} okText={t('action.save')} confirmLoading={record.isPending} onCancel={onClose}>
      {record.error ? <ProblemAlert error={record.error} style={{ marginBottom: 12 }} /> : null}
      <p>{tt('detail.resultsHint')}</p>
      <Form form={form}>
        <Form.List name="lines">
          {(fields) => (
            <Table
              size="small"
              pagination={false}
              rowKey="key"
              dataSource={fields}
              columns={[
                { title: tt('detail.employee'), key: 'e', render: (_, f) => `${enrolled[f.name]?.employeeNo ?? ''} – ${enrolled[f.name]?.employeeName ?? ''}` },
                { title: tt('mine.attendance'), key: 'a', render: (_, f) => (enrolled[f.name]?.attendancePct == null ? '—' : `${enrolled[f.name]?.attendancePct}%`) },
                {
                  title: tt('mine.result'),
                  key: 'r',
                  render: (_, f) => (
                    <Form.Item name={[f.name, 'resultCode']} noStyle>
                      <Select
                        allowClear
                        aria-label={`${tt('mine.result')} ${enrolled[f.name]?.employeeNo ?? ''}`}
                        style={{ width: 130 }}
                        options={['PASS', 'FAIL'].map((x) => ({ value: x, label: tt(`results.${x}`) }))}
                      />
                    </Form.Item>
                  ),
                },
                {
                  title: tt('detail.score'),
                  key: 's',
                  render: (_, f) => (
                    <Form.Item name={[f.name, 'score']} noStyle>
                      <InputNumber aria-label={`${tt('detail.score')} ${enrolled[f.name]?.employeeNo ?? ''}`} min={0} />
                    </Form.Item>
                  ),
                },
                {
                  title: t('field.note'),
                  key: 'n',
                  render: (_, f) => (
                    <Form.Item name={[f.name, 'note']} noStyle>
                      <Input />
                    </Form.Item>
                  ),
                },
              ]}
            />
          )}
        </Form.List>
      </Form>
    </Modal>
  );
}

interface EditForm {
  title: string;
  dates: [Dayjs, Dayjs];
  totalHours: number;
  capacity?: number | null;
  costAmount?: number | null;
  enrolmentMode: string;
  minAttendancePct?: number | null;
  trainerName?: string;
  locationText?: string;
  provider?: string;
}

function EditSessionDrawer({ session, open, onClose }: { session: SessionView; open: boolean; onClose: () => void }) {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<EditForm>();
  const update = useUpdateSession();

  useEffect(() => {
    if (!open) return;
    form.setFieldsValue({
      title: session.title,
      dates: [dayjs(session.startDate), dayjs(session.endDate)],
      totalHours: session.totalHours,
      capacity: session.capacity ?? null,
      costAmount: session.costAmount ?? null,
      enrolmentMode: session.enrolmentMode,
      minAttendancePct: session.minAttendancePct ?? null,
      trainerName: session.trainerName ?? undefined,
      locationText: session.locationText ?? undefined,
      provider: session.provider ?? undefined,
    });
    update.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: EditForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await update.mutateAsync({
        id: session.id,
        body: {
          courseId: session.courseId,
          code: session.code,
          legalEntityId: session.legalEntityId ?? null,
          deliveryMode: session.deliveryMode ?? null,
          trainerEmploymentId: session.trainerEmploymentId ?? null,
          currencyCode: session.currencyCode,
          title: v.title.trim(),
          startDate: toIsoDate(v.dates[0]) as string,
          endDate: toIsoDate(v.dates[1]) as string,
          totalHours: v.totalHours,
          capacity: v.capacity ?? null,
          costAmount: v.costAmount ?? null,
          enrolmentMode: v.enrolmentMode,
          minAttendancePct: v.minAttendancePct ?? null,
          trainerName: v.trainerName?.trim() || null,
          locationText: v.locationText?.trim() || null,
          provider: v.provider?.trim() || null,
          version: session.version,
        },
      });
      fb.done(tt('detail.saved'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: tt('sessions.required') }];
  return (
    <FormDrawer open={open} onClose={onClose} title={tt('detail.edit')} onSubmit={() => void submit()} submitting={update.isPending} error={update.error}>
      <Form form={form} layout="vertical">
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
          <Select options={ENROLMENT_MODES.map((m) => ({ value: m, label: tt(`modes.${m}`) }))} />
        </Form.Item>
        <Form.Item name="minAttendancePct" label={tt('sessions.minAttendance')}>
          <InputNumber min={0} max={100} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="trainerName" label={tt('detail.trainer')}>
          <Input />
        </Form.Item>
        <Form.Item name="locationText" label={tt('detail.location')}>
          <Input />
        </Form.Item>
        <Form.Item name="provider" label={tt('courses.provider')}>
          <Input />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
