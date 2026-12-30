import { useMemo, useState } from 'react';
import { Alert, Button, DatePicker, Form, Input, List, Modal, Select, Space, Table, Tag, Typography } from 'antd';
import { ArrowLeftOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem, type ISODate, type UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDate } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { EmployeeSelect } from '../../common';
import { useShifts } from '../schedules/queries';
import { useLookupLabels } from '../schedules/helpers';
import type { DayKind, LinesRequest, RosterFinding, RosterLine } from './api';
import { useRoster, useRosterAction } from './queries';
import { ROSTER_NS } from './i18n';

const KIND_COLOURS: Record<DayKind, string> = { WORK: 'blue', REST: 'default', OFF: 'default' };

interface Cell {
  employmentId?: UUID;
  workDate?: ISODate;
  line?: RosterLine;
}

interface LineForm {
  employmentId: UUID;
  workDate: Dayjs;
  dayKind: DayKind;
  shiftId?: UUID;
  note?: string;
}

/** Problem `findings` of a refused publication / line change (`roster-invalid`), else null. */
function blockingFindings(e: unknown): RosterFinding[] | null {
  if (e instanceof ApiProblem && e.code === 'roster-invalid') return (e.problem.findings as RosterFinding[] | undefined) ?? [];
  return null;
}

/** One roster: the employee × day grid, its actions (fill, validate, publish, copy, cancel) and the findings. */
export function RosterDetail({ id, onBack, onOpen }: { id: UUID; onBack: () => void; onOpen: (id: UUID) => void }) {
  const { t } = useTranslation(ROSTER_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const labels = useLookupLabels();
  const q = useRoster(id);
  const shifts = useShifts();
  const act = useRosterAction();
  const canEdit = usePermission(P.ROSTER_UPDATE);
  const canPublish = usePermission(P.ROSTER_PUBLISH);
  const canOverride = usePermission(P.ROSTER_OVERRIDE);
  const [findings, setFindings] = useState<RosterFinding[] | null>(null);
  const [cell, setCell] = useState<Cell | null>(null);
  const [override, setOverride] = useState<null | ((reason: string) => Promise<void>)>(null);
  const [copying, setCopying] = useState(false);
  const [cancelling, setCancelling] = useState(false);
  const [lineForm] = Form.useForm<LineForm>();
  const [reasonForm] = Form.useForm<{ reason: string }>();
  const [copyForm] = Form.useForm<{ periodStart: Dayjs; name?: string }>();
  const [cancelForm] = Form.useForm<{ reason: string }>();
  const kind = Form.useWatch('dayKind', lineForm);

  const view = q.data;
  const roster = view?.roster;
  const editable = canEdit && roster && roster.status !== 'CANCELLED';
  const dates = useMemo(() => {
    if (!roster) return [] as ISODate[];
    const out: ISODate[] = [];
    for (let d = dayjs(roster.periodStart); !d.isAfter(dayjs(roster.periodEnd)); d = d.add(1, 'day')) out.push(d.format(ISO_DATE));
    return out;
  }, [roster]);
  const rows = useMemo(() => {
    const byEmp = new Map<UUID, { employmentId: UUID; label: string; lines: Record<ISODate, RosterLine> }>();
    for (const l of view?.lines ?? []) {
      const r = byEmp.get(l.employmentId) ?? { employmentId: l.employmentId, label: l.employeeLabel ?? l.employmentId.slice(-8), lines: {} };
      r.lines[l.workDate] = l;
      byEmp.set(l.employmentId, r);
    }
    return [...byEmp.values()].sort((a, b) => a.label.localeCompare(b.label));
  }, [view]);

  if (!roster) {
    return <div>{q.error ? <ProblemAlert error={q.error} /> : null}</div>;
  }

  /** Runs a change; a `roster-invalid` refusal shows the findings and, with the override permission, asks a reason. */
  const guarded = async (run: (overrideReason?: string) => Promise<unknown>, done: string) => {
    try {
      await run();
      fb.done(done);
    } catch (e) {
      const f = blockingFindings(e);
      if (f === null) {
        fb.failed(e);
        return;
      }
      setFindings(f);
      if (canOverride) {
        setOverride(() => async (reason: string) => {
          await run(reason);
          fb.done(done);
        });
      } else {
        fb.failed(e);
      }
    }
  };

  const saveLine = async (v: LineForm) => {
    const body: LinesRequest = {
      version: roster.version,
      lines: [
        {
          employmentId: v.employmentId,
          workDate: v.workDate.format(ISO_DATE),
          dayKind: v.dayKind,
          shiftId: v.dayKind === 'WORK' ? (v.shiftId ?? null) : null,
          note: v.note ?? null,
        },
      ],
    };
    setCell(null);
    await guarded((overrideReason) => act.lines.mutateAsync({ id, body: { ...body, overrideReason } }), tc('common.saved'));
  };

  const removeLine = async () => {
    if (!cell?.line) return;
    const line = cell.line;
    setCell(null);
    await guarded(
      (overrideReason) =>
        act.lines.mutateAsync({ id, body: { version: roster.version, remove: [{ employmentId: line.employmentId, workDate: line.workDate }], overrideReason } }),
      tc('common.saved'),
    );
  };

  const openCell = (c: Cell) => {
    setCell(c);
    lineForm.setFieldsValue({
      employmentId: c.employmentId,
      workDate: c.workDate ? dayjs(c.workDate) : undefined,
      dayKind: c.line?.dayKind ?? 'WORK',
      shiftId: c.line?.shiftId ?? undefined,
      note: c.line?.note ?? undefined,
    });
  };

  const validate = async () => {
    try {
      const v = await act.validate.mutateAsync(id);
      setFindings(v.findings);
      fb.done(t('detail.validated', { count: v.findingCount, blocking: v.blockingCount }));
    } catch (e) {
      fb.failed(e);
    }
  };

  const columns = [
    { title: t('field.employee'), dataIndex: 'label', fixed: 'left' as const, width: 220 },
    ...dates.map((d) => ({
      title: (
        <span>
          {dayjs(d).format('DD/MM')}
          <br />
          <Typography.Text type="secondary">{dayjs(d).format('dd')}</Typography.Text>
        </span>
      ),
      key: d,
      width: 64,
      render: (_: unknown, r: (typeof rows)[number]) => {
        const l = r.lines[d];
        const text = !l ? '·' : l.dayKind === 'WORK' ? (l.shiftCode ?? '?') : t(`kindShort.${l.dayKind}`);
        const label = `${r.label} ${formatDate(d)}`;
        return editable ? (
          <Button size="small" type="text" aria-label={label} onClick={() => openCell({ employmentId: r.employmentId, workDate: d, line: l })}>
            {l ? <Tag color={KIND_COLOURS[l.dayKind]}>{text}</Tag> : text}
          </Button>
        ) : l ? (
          <Tag color={KIND_COLOURS[l.dayKind]}>{text}</Tag>
        ) : (
          text
        );
      },
    })),
  ];

  return (
    <div>
      <PageHeader
        title={roster.name}
        subTitle={`${labels.orgUnit(roster.orgUnitId)}${roster.locationId ? ` · ${labels.location(roster.locationId)}` : ''} · ${formatDate(roster.periodStart)} – ${formatDate(roster.periodEnd)}`}
        extra={
          <Space wrap>
            <Button icon={<ArrowLeftOutlined />} onClick={onBack}>
              {tc('action.back')}
            </Button>
            <StatusTag status={roster.status} labels={t('status', { returnObjects: true }) as Record<string, string>} />
            {editable && roster.status === 'DRAFT' ? (
              <Button
                onClick={async () => {
                  try {
                    await act.fill.mutateAsync({ id, version: roster.version });
                    fb.done(t('detail.filled'));
                  } catch (e) {
                    fb.failed(e);
                  }
                }}
              >
                {t('detail.fill')}
              </Button>
            ) : null}
            {editable ? <Button onClick={() => openCell({})}>{t('detail.addLine')}</Button> : null}
            {editable ? <Button onClick={validate}>{t('detail.validate')}</Button> : null}
            {canPublish && roster.status === 'DRAFT' ? (
              <Button
                type="primary"
                onClick={() => guarded((overrideReason) => act.publish.mutateAsync({ id, version: roster.version, overrideReason }), t('detail.published'))}
              >
                {t('detail.publish')}
              </Button>
            ) : null}
            {canEdit ? <Button onClick={() => setCopying(true)}>{tc('action.copy')}</Button> : null}
            {editable ? (
              <Button danger onClick={() => setCancelling(true)}>
                {t('detail.cancel')}
              </Button>
            ) : null}
          </Space>
        }
      />
      {roster.overrideReason ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('detail.overridden', { reason: roster.overrideReason })} /> : null}
      {roster.cancelReason ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('detail.cancelled', { reason: roster.cancelReason })} /> : null}
      {findings ? (
        <Alert
          style={{ marginBottom: 12 }}
          type={findings.some((f) => f.severity === 'BLOCKING') ? 'error' : findings.length ? 'warning' : 'success'}
          showIcon
          closable
          onClose={() => setFindings(null)}
          message={findings.length ? t('detail.findingsTitle', { count: findings.length }) : t('detail.noFindings')}
          description={
            findings.length ? (
              <List
                size="small"
                dataSource={findings}
                renderItem={(f) => (
                  <List.Item>
                    <Space wrap>
                      <Tag color={f.severity === 'BLOCKING' ? 'red' : 'gold'}>{t(`severity.${f.severity}`)}</Tag>
                      {f.employeeLabel ? <Typography.Text strong>{f.employeeLabel}</Typography.Text> : null}
                      {f.workDate ? formatDate(f.workDate) : null}
                      <span>{t(`finding.${f.code}`, { defaultValue: f.message })}</span>
                    </Space>
                  </List.Item>
                )}
              />
            ) : null
          }
        />
      ) : null}
      <Table
        size="small"
        rowKey="employmentId"
        dataSource={rows}
        columns={columns}
        pagination={false}
        scroll={{ x: 220 + dates.length * 64 }}
        loading={q.isFetching}
        locale={{ emptyText: t('detail.empty') }}
      />

      <Modal
        open={!!cell}
        title={cell?.line ? t('detail.editLine') : t('detail.addLine')}
        onCancel={() => setCell(null)}
        onOk={() => lineForm.submit()}
        okText={tc('action.save')}
        destroyOnHidden
        footer={(_, { OkBtn, CancelBtn }) => (
          <>
            {cell?.line ? (
              <Button danger onClick={removeLine}>
                {t('detail.removeLine')}
              </Button>
            ) : null}
            <CancelBtn />
            <OkBtn />
          </>
        )}
      >
        <Form<LineForm> form={lineForm} layout="vertical" onFinish={saveLine}>
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true }]} hidden={!!cell?.employmentId}>
            <EmployeeSelect aria-label={t('field.employee')} legalEntityId={roster.legalEntityId} />
          </Form.Item>
          <Form.Item name="workDate" label={t('field.workDate')} rules={[{ required: true }]} hidden={!!cell?.workDate}>
            <DatePicker
              format={DATE_FORMAT}
              aria-label={t('field.workDate')}
              disabledDate={(d) => d.isBefore(dayjs(roster.periodStart), 'day') || d.isAfter(dayjs(roster.periodEnd), 'day')}
            />
          </Form.Item>
          <Form.Item name="dayKind" label={t('field.dayKind')} rules={[{ required: true }]}>
            <Select<DayKind>
              aria-label={t('field.dayKind')}
              options={(['WORK', 'OFF', 'REST'] as const).map((k) => ({ value: k, label: t(`kind.${k}`) }))}
            />
          </Form.Item>
          {kind === 'WORK' ? (
            <Form.Item name="shiftId" label={t('field.shift')} rules={[{ required: true }]}>
              <Select<UUID>
                aria-label={t('field.shift')}
                showSearch
                optionFilterProp="label"
                options={(shifts.data ?? [])
                  .filter((s) => s.status === 'ACTIVE')
                  .map((s) => ({ value: s.id, label: `${s.code} (${s.startTime.slice(0, 5)}–${s.endTime.slice(0, 5)})` }))}
              />
            </Form.Item>
          ) : null}
          <Form.Item name="note" label={tc('field.note')} rules={[{ max: 500 }]}>
            <Input aria-label={tc('field.note')} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal
        open={!!override}
        title={t('detail.overrideTitle')}
        okText={t('detail.overrideConfirm')}
        onCancel={() => setOverride(null)}
        onOk={() => reasonForm.submit()}
        destroyOnHidden
      >
        <Typography.Paragraph>{t('detail.overrideIntro')}</Typography.Paragraph>
        <Form<{ reason: string }>
          form={reasonForm}
          layout="vertical"
          onFinish={async ({ reason }) => {
            const run = override;
            setOverride(null);
            reasonForm.resetFields();
            try {
              await run?.(reason);
              setFindings(null);
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form.Item name="reason" label={tc('field.reason')} rules={[{ required: true, max: 1000 }]}>
            <Input.TextArea aria-label={tc('field.reason')} rows={3} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal open={copying} title={t('detail.copyTitle')} okText={tc('action.copy')} onCancel={() => setCopying(false)} onOk={() => copyForm.submit()} destroyOnHidden>
        <Form<{ periodStart: Dayjs; name?: string }>
          form={copyForm}
          layout="vertical"
          onFinish={async (v) => {
            try {
              const r = await act.copy.mutateAsync({ id, periodStart: v.periodStart.format(ISO_DATE), name: v.name });
              setCopying(false);
              fb.done(t('detail.copied', { copied: r.copiedLines, skipped: r.skippedLines }));
              onOpen(r.roster.roster.id);
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form.Item name="periodStart" label={t('detail.copyStart')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} aria-label={t('detail.copyStart')} />
          </Form.Item>
          <Form.Item name="name" label={t('field.name')}>
            <Input aria-label={t('field.name')} placeholder={roster.name} />
          </Form.Item>
        </Form>
      </Modal>

      <Modal open={cancelling} title={t('detail.cancel')} okText={tc('action.confirm')} okButtonProps={{ danger: true }} onCancel={() => setCancelling(false)} onOk={() => cancelForm.submit()} destroyOnHidden>
        <Form<{ reason: string }>
          form={cancelForm}
          layout="vertical"
          onFinish={async ({ reason }) => {
            try {
              await act.cancel.mutateAsync({ id, version: roster.version, reason });
              setCancelling(false);
              fb.done(t('detail.cancelledDone'));
            } catch (e) {
              fb.failed(e);
            }
          }}
        >
          <Form.Item name="reason" label={tc('field.reason')} rules={[{ required: true, max: 1000 }]}>
            <Input.TextArea aria-label={tc('field.reason')} rows={3} />
          </Form.Item>
        </Form>
      </Modal>
    </div>
  );
}
