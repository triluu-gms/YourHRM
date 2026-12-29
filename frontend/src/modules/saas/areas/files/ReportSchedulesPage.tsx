import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Select, Space, Switch, Tag, TimePicker, Tooltip } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { ExportFormat, ExportLang, ParameterValues, ReportSchedule, ScheduleChannel, ScheduleFrequency, ScheduleRequest } from './api';
import { BACKGROUND_COLOURS } from './BackgroundExportsPage';
import { useCreateSchedule, useLegalEntities, useRunSchedule, useSchedules, useSetScheduleActive, useUpdateSchedule } from './queries';
import { FILES_NS } from './i18n';

const FREQUENCIES: ScheduleFrequency[] = ['DAILY', 'WEEKLY', 'MONTHLY', 'ON_PAYROLL_CLOSE'];
const CHANNELS: ScheduleChannel[] = ['IN_APP', 'EMAIL'];
/** D-dev2-14: the runner paused the schedule because its owner may no longer run the report. */
const PAUSED = 'PAUSED_OWNER_INELIGIBLE';

/** What a new schedule copies from the report screen (the parameters, columns, format and language in use). */
export interface ScheduleSeed {
  reportCode: string;
  reportName: string;
  parameters: ParameterValues;
  columns: string[];
  format: ExportFormat;
  lang: ExportLang;
}

/** Human summary of when a schedule runs, e.g. "Every Monday at 07:30". */
export function useWhen() {
  const { t } = useTranslation(FILES_NS);
  return (s: Pick<ReportSchedule, 'frequency' | 'dayOfWeek' | 'dayOfMonth' | 'runTime'>) => {
    const time = (s.runTime ?? '').slice(0, 5);
    if (s.frequency === 'WEEKLY') return t('schedules.whenWeekly', { day: t(`schedules.dow.${s.dayOfWeek ?? 1}`), time });
    if (s.frequency === 'MONTHLY') return t('schedules.whenMonthly', { day: s.dayOfMonth ?? 1, time });
    if (s.frequency === 'ON_PAYROLL_CLOSE') return t('schedules.whenPayrollClose');
    return t('schedules.whenDaily', { time });
  };
}

/**
 * The caller's scheduled reports (BR-SAAS-048): when each runs (Vietnam time), the next and last run, pause / resume,
 * run now and edit. A run is a background export of the owner's own data scope and masking (see "My exports");
 * delivery is in-app, or an e-mail with the link (never the file). New schedules start from a report screen. A
 * schedule whose owner may no longer run it is paused by the runner and shown as such; it never resumes by itself.
 */
export function ReportSchedulesPage() {
  const { t } = useTranslation(FILES_NS);
  const fb = useFeedback();
  const q = useSchedules();
  const active = useSetScheduleActive();
  const run = useRunSchedule();
  const when = useWhen();
  const pausedWhy = (reason?: string | null) => {
    const key = reason?.startsWith('user-') ? 'user' : reason === 'not-found' || reason === 'export-not-permitted' ? reason : 'other';
    return t(`schedules.pausedWhy.${key}`);
  };
  const [editing, setEditing] = useState<ReportSchedule | null>(null);

  const toggle = async (s: ReportSchedule, on: boolean) => {
    try {
      await active.mutateAsync({ id: s.id, active: on });
      fb.done(on ? t('schedules.resumed') : t('schedules.paused'));
    } catch (e) {
      fb.failed(e);
    }
  };
  const runNow = async (s: ReportSchedule) => {
    try {
      await run.mutateAsync(s.id);
      fb.done(t('schedules.queued'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={t('schedules.title')} subTitle={t('schedules.subTitle')} />
      {q.error ? <ProblemAlert error={q.error} style={{ marginBottom: 12 }} /> : null}
      {(q.data ?? []).some((s) => s.lastStatus === PAUSED) ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('schedules.pausedAlert')} data-testid="schedules-paused" />
      ) : null}
      <DataTable<ReportSchedule>
        data={q.data}
        isLoading={q.isLoading}
        columns={[
          { title: t('schedules.name'), dataIndex: 'name' },
          { title: t('exports.report'), dataIndex: 'reportCode' },
          { title: t('schedules.when'), key: 'when', render: (_, s) => when(s) },
          { title: t('schedules.channel'), dataIndex: 'channel', render: (c: string) => t(`schedules.channelValue.${c}`, { defaultValue: c }) },
          { title: t('schedules.nextRunAt'), dataIndex: 'nextRunAt', render: (v?: string | null) => formatDateTime(v) },
          {
            title: t('schedules.lastRun'),
            key: 'last',
            render: (_, s) =>
              s.lastStatus === PAUSED ? (
                <Tooltip title={pausedWhy(s.pausedReason)}>
                  <Tag color="red">{t('schedules.pausedIneligible')}</Tag>
                </Tooltip>
              ) : s.lastRunAt ? (
                <Space size={4}>
                  {formatDateTime(s.lastRunAt)}
                  {s.lastStatus ? <Tag color={BACKGROUND_COLOURS[s.lastStatus] ?? 'default'}>{t(`exports.statusValue.${s.lastStatus}`, { defaultValue: s.lastStatus })}</Tag> : null}
                </Space>
              ) : null,
          },
          {
            title: t('schedules.active'),
            dataIndex: 'active',
            render: (on: boolean, s) => <Switch aria-label={t('schedules.active')} checked={on} loading={active.isPending} onChange={(v) => void toggle(s, v)} />,
          },
          {
            key: 'actions',
            render: (_, s) => (
              <Space>
                <Button size="small" onClick={() => void runNow(s)}>
                  {t('schedules.runNow')}
                </Button>
                <Button size="small" onClick={() => setEditing(s)}>
                  {t('schedules.edit')}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      {editing ? <ScheduleDrawer schedule={editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

interface ScheduleFormValues {
  name: string;
  frequency: ScheduleFrequency;
  dayOfWeek?: number;
  dayOfMonth?: number;
  runTime?: dayjs.Dayjs;
  channel: ScheduleChannel;
  legalEntityId?: string;
}

/** New schedule (from a report screen, `seed`) or edit of an existing one (`schedule`). */
export function ScheduleDrawer({ seed, schedule, onClose }: { seed?: ScheduleSeed; schedule?: ReportSchedule; onClose: () => void }) {
  const { t } = useTranslation(FILES_NS);
  const fb = useFeedback();
  const create = useCreateSchedule();
  const update = useUpdateSchedule();
  const [form] = Form.useForm<ScheduleFormValues>();
  const frequency = Form.useWatch('frequency', form);
  const mutation = schedule ? update : create;
  const legalEntities = useLegalEntities();
  const payrollClose = frequency === 'ON_PAYROLL_CLOSE';

  const initial: Partial<ScheduleFormValues> = schedule
    ? {
        name: schedule.name,
        frequency: schedule.frequency as ScheduleFrequency,
        dayOfWeek: schedule.dayOfWeek ?? 1,
        dayOfMonth: schedule.dayOfMonth ?? 1,
        runTime: dayjs(schedule.runTime.slice(0, 5), 'HH:mm'),
        channel: schedule.channel as ScheduleChannel,
        legalEntityId: schedule.legalEntityId ?? undefined,
      }
    : { name: seed?.reportName ?? '', frequency: 'WEEKLY', dayOfWeek: 1, dayOfMonth: 1, runTime: dayjs('07:00', 'HH:mm'), channel: 'IN_APP' };

  const submit = async () => {
    let v: ScheduleFormValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const base = schedule
      ? {
          reportCode: schedule.reportCode,
          parameters: schedule.parameters as ParameterValues,
          columns: schedule.columns,
          format: schedule.format,
          lang: schedule.lang,
          active: schedule.active,
        }
      : { reportCode: seed!.reportCode, parameters: seed!.parameters, columns: seed!.columns, format: seed!.format, lang: seed!.lang, active: true };
    const body: ScheduleRequest = {
      ...base,
      name: v.name.trim(),
      frequency: v.frequency,
      dayOfWeek: v.frequency === 'WEEKLY' ? v.dayOfWeek : null,
      dayOfMonth: v.frequency === 'MONTHLY' ? v.dayOfMonth : null,
      runTime: (v.runTime ?? (form.getFieldValue('runTime') as dayjs.Dayjs | undefined) ?? dayjs('06:00', 'HH:mm')).format('HH:mm'),
      channel: v.channel,
      legalEntityId: v.frequency === 'ON_PAYROLL_CLOSE' ? v.legalEntityId : null,
    };
    try {
      if (schedule) await update.mutateAsync({ id: schedule.id, body });
      else await create.mutateAsync(body);
      fb.done(t('schedules.saved'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={schedule ? t('schedules.editTitle') : t('schedules.newTitle')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
      submitLabel={t('schedules.save')}
    >
      <Form form={form} layout="vertical" initialValues={initial}>
        <Form.Item name="name" label={t('schedules.name')} rules={[{ required: true, whitespace: true, message: t('report.required') }]}>
          <Input maxLength={200} />
        </Form.Item>
        <Form.Item name="frequency" label={t('schedules.frequency')} rules={[{ required: true }]}>
          <Select aria-label={t('schedules.frequency')} options={FREQUENCIES.map((f) => ({ value: f, label: t(`schedules.frequencyValue.${f}`) }))} />
        </Form.Item>
        {frequency === 'WEEKLY' ? (
          <Form.Item name="dayOfWeek" label={t('schedules.dayOfWeek')} rules={[{ required: true }]}>
            <Select aria-label={t('schedules.dayOfWeek')} options={[1, 2, 3, 4, 5, 6, 7].map((d) => ({ value: d, label: t(`schedules.dow.${d}`) }))} />
          </Form.Item>
        ) : null}
        {frequency === 'MONTHLY' ? (
          <Form.Item name="dayOfMonth" label={t('schedules.dayOfMonth')} extra={t('schedules.dayOfMonthHint')} rules={[{ required: true }]}>
            <InputNumber min={1} max={28} precision={0} />
          </Form.Item>
        ) : null}
        {payrollClose ? (
          <Form.Item name="legalEntityId" label={t('schedules.legalEntity')} extra={t('schedules.payrollCloseHint')} rules={[{ required: true, message: t('report.required') }]}>
            <Select
              aria-label={t('schedules.legalEntity')}
              loading={legalEntities.isLoading}
              options={(legalEntities.data ?? []).map((le) => ({ value: le.id, label: le.current?.shortName ?? le.current?.legalNameVi ?? le.code }))}
            />
          </Form.Item>
        ) : (
          <Form.Item name="runTime" label={t('schedules.runTime')} extra={t('schedules.runTimeHint')} rules={[{ required: true }]}>
            <TimePicker format="HH:mm" minuteStep={5} needConfirm={false} />
          </Form.Item>
        )}
        <Form.Item name="channel" label={t('schedules.channel')} extra={t('schedules.channelHint')} rules={[{ required: true }]}>
          <Select aria-label={t('schedules.channel')} options={CHANNELS.map((c) => ({ value: c, label: t(`schedules.channelValue.${c}`) }))} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
