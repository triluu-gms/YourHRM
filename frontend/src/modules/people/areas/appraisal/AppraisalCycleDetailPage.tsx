import { useEffect, useState } from 'react';
import { Alert, Button, Card, DatePicker, Form, Input, InputNumber, Modal, Select, Space, Statistic, Tabs, Tag } from 'antd';
import type { Dayjs } from 'dayjs';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { applyFieldErrors, OrgUnitName, OrgUnitSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { GOAL_KINDS, type AppraisalView, type CalibrationSession, type CycleView, type GoalKind, type GoalView, type TemplateView } from './api';
import {
  useAddCycleGoal,
  useCalibrate,
  useCalibrationSessions,
  useCancelCycle,
  useCascadeGoal,
  useCloseSession,
  useCycle,
  useCycleAppraisals,
  useCycleGoals,
  useDistribution,
  useFinaliseCycle,
  useKpis,
  useOpenSession,
  useTemplates,
} from './queries';
import { APPRAISAL_NS } from './i18n';
import { AppraisalStatusTag } from './AppraisalStatusTag';

/**
 * One appraisal cycle (BR-PPL-090..093): its appraisals, company / org-unit goals and their cascade, the rating
 * distribution against the guide, calibration sessions, calibration of single appraisals and the finalisation.
 */
export function AppraisalCycleDetailPage({ cycleId }: { cycleId: UUID }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.APPRAISAL_UPDATE);
  const canReview = usePermission(P.APPRAISAL_REVIEW);
  const canCalibrate = usePermission(P.APPRAISAL_CALIBRATE);
  const cycleQ = useCycle(cycleId);
  const templates = useTemplates();
  const finalise = useFinaliseCycle();
  const cancel = useCancelCycle();
  const c = cycleQ.data;

  if (cycleQ.error) return <ProblemAlert error={cycleQ.error} />;
  if (!c) return null;
  const template = templates.data?.find((x) => x.id === c.templateId);
  const closed = c.phase === 'CLOSED' || c.phase === 'CANCELLED';

  const doFinalise = async () => {
    try {
      const r = await finalise.mutateAsync({ id: c.id, version: c.version });
      fb.done(ta('cycleDetail.finalised', { count: r.finalised }));
      if (r.deviations.length > 0) fb.done(ta('calibration.deviationWarning', { count: r.deviations.length }));
    } catch (e) {
      fb.failed(e);
    }
  };
  const doCancel = async () => {
    try {
      await cancel.mutateAsync({ id: c.id, version: c.version });
      fb.done(ta('cycleDetail.cancelled'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={`${c.code} – ${c.name}`}
        breadcrumb={[{ label: ta('cycles.title'), to: '/people/appraisal-cycles' }, { label: c.code }]}
        extra={
          canUpdate && !closed ? (
            <Space>
              {c.phase === 'CALIBRATION' && (
                <ConfirmButton type="primary" title={ta('cycleDetail.finaliseConfirm')} onConfirm={doFinalise}>
                  {ta('cycleDetail.finalise')}
                </ConfirmButton>
              )}
              <ConfirmButton danger title={ta('cycleDetail.cancelConfirm')} onConfirm={doCancel}>
                {ta('cycleDetail.cancel')}
              </ConfirmButton>
            </Space>
          ) : null
        }
      />
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: ta('cycles.type'), value: ta(`types.${c.cycleType}`, { defaultValue: c.cycleType }) },
          { label: ta('cycles.period'), value: `${formatDate(c.periodStart)} – ${formatDate(c.periodEnd)}` },
          { label: ta('cycles.phase'), value: <Tag color="blue">{ta(`phases.${c.phase}`)}</Tag> },
          { label: ta('cycles.template'), value: template ? `${template.code} – ${template.name}` : '—' },
          { label: ta('cycles.goalSettingDue'), value: formatDate(c.goalSettingDue) },
          { label: ta('cycles.selfReviewDue'), value: formatDate(c.selfReviewDue) },
          { label: ta('cycles.managerReviewDue'), value: formatDate(c.managerReviewDue) },
          { label: ta('cycles.count'), value: c.appraisalCount },
        ]}
      />
      <Tabs
        items={[
          { key: 'appraisals', label: ta('cycleDetail.appraisals'), children: <CycleAppraisals cycle={c} template={template} canCalibrate={canCalibrate} /> },
          ...(canReview || canUpdate
            ? [{ key: 'goals', label: ta('cycleDetail.goals'), children: <CycleGoals cycle={c} canUpdate={canUpdate && !closed} /> }]
            : []),
          ...(canCalibrate
            ? [{ key: 'calibration', label: ta('cycleDetail.calibration'), children: <Calibration cycle={c} template={template} /> }]
            : []),
        ]}
      />
    </div>
  );
}

function CycleAppraisals({ cycle, template, canCalibrate }: { cycle: CycleView; template?: TemplateView; canCalibrate: boolean }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const q = useCycleAppraisals(cycle.id);
  const [calibrating, setCalibrating] = useState<AppraisalView | null>(null);
  return (
    <>
      <DataTable<AppraisalView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: ta('cycleDetail.noAppraisals') }}
        columns={[
          { title: ta('team.employeeNo'), dataIndex: 'employeeNo' },
          {
            title: ta('team.employee'),
            dataIndex: 'employeeName',
            render: (v: string, a) => (
              <Link to="/people/appraisals/$appraisalId" params={{ appraisalId: a.id }}>
                {v}
              </Link>
            ),
          },
          { title: ta('cycles.phase'), dataIndex: 'status', render: (v: string) => <AppraisalStatusTag status={v} /> },
          { title: ta('mine.goals'), dataIndex: 'goalsStatus', render: (v: string | null) => (v ? ta(`goalsStatuses.${v}`, { defaultValue: v }) : '—') },
          { title: ta('mine.selfScore'), dataIndex: 'selfScore', align: 'right', render: (v: number | null) => v ?? '—' },
          { title: ta('team.managerScore'), dataIndex: 'managerScore', align: 'right', render: (v: number | null) => v ?? '—' },
          { title: ta('team.proposedRating'), dataIndex: 'proposedRatingCode', render: (v: string | null) => v ?? '—' },
          {
            title: ta('peer.average'),
            key: 'peer',
            align: 'right',
            render: (_, a) => ((a.peersInvited ?? 0) > 0 ? `${a.peerAverage ?? '—'} (${a.peersSubmitted ?? 0}/${a.peersInvited})` : '—'),
          },
          { title: ta('mine.rating'), dataIndex: 'ratingCode', render: (v: string | null) => (v ? <Tag color="green">{v}</Tag> : '—') },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, a) =>
              canCalibrate && a.status === 'CALIBRATION' ? (
                <Button type="link" size="small" onClick={() => setCalibrating(a)}>
                  {ta('calibration.calibrate')}
                </Button>
              ) : null,
          },
        ]}
      />
      <CalibrateDrawer cycle={cycle} template={template} appraisal={calibrating} onClose={() => setCalibrating(null)} />
    </>
  );
}

interface CalibrateForm {
  ratingCode: string;
  score?: number | null;
  sessionId?: UUID | null;
  reason?: string;
}

function CalibrateDrawer({
  cycle,
  template,
  appraisal,
  onClose,
}: {
  cycle: CycleView;
  template?: TemplateView;
  appraisal: AppraisalView | null;
  onClose: () => void;
}) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CalibrateForm>();
  const calibrate = useCalibrate();
  const sessions = useCalibrationSessions(cycle.id, !!appraisal);
  const rating = Form.useWatch('ratingCode', form);

  useEffect(() => {
    if (!appraisal) return;
    form.resetFields();
    form.setFieldsValue({ ratingCode: appraisal.ratingCode ?? appraisal.proposedRatingCode ?? undefined, score: appraisal.score ?? null });
    calibrate.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [appraisal, form]);

  const submit = async () => {
    if (!appraisal) return;
    let v: CalibrateForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await calibrate.mutateAsync({
        appraisalId: appraisal.id,
        body: { ratingCode: v.ratingCode, score: v.score ?? null, sessionId: v.sessionId ?? null, reason: v.reason?.trim() || null, version: appraisal.version },
      });
      fb.done(ta('calibration.calibrated'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const reasonNeeded = !!appraisal && !!rating && rating !== appraisal.proposedRatingCode;
  return (
    <FormDrawer
      open={!!appraisal}
      onClose={onClose}
      title={appraisal ? `${ta('calibration.calibrate')} – ${appraisal.employeeName}` : ''}
      onSubmit={() => void submit()}
      submitting={calibrate.isPending}
      error={calibrate.error}
    >
      {appraisal && (
        <DescriptionList
          column={1}
          style={{ marginBottom: 16 }}
          items={[
            { label: ta('team.managerScore'), value: appraisal.managerScore },
            { label: ta('team.proposedRating'), value: appraisal.proposedRatingCode },
          ]}
        />
      )}
      <Form form={form} layout="vertical">
        <Form.Item name="ratingCode" label={ta('mine.rating')} rules={[{ required: true, message: ta('cycles.required') }]}>
          <Select options={(template?.ratingScale ?? []).map((b) => ({ value: b.code, label: `${b.code} – ${b.name}` }))} />
        </Form.Item>
        <Form.Item name="score" label={ta('calibration.score')}>
          <InputNumber min={0} max={template?.scoreMax} step={0.1} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="sessionId" label={ta('calibration.session')}>
          <Select
            allowClear
            options={(sessions.data ?? []).filter((s) => s.status === 'OPEN').map((s) => ({ value: s.id, label: `${s.name} (${formatDate(s.sessionDate)})` }))}
          />
        </Form.Item>
        <Form.Item
          name="reason"
          label={ta('calibration.reason')}
          rules={reasonNeeded ? [{ required: true, message: ta('calibration.reasonRequired') }] : []}
        >
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function CycleGoals({ cycle, canUpdate }: { cycle: CycleView; canUpdate: boolean }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const q = useCycleGoals(cycle.id);
  const cascade = useCascadeGoal();
  const [adding, setAdding] = useState(false);
  const [cascading, setCascading] = useState<GoalView | null>(null);
  const [weight, setWeight] = useState<number | null>(null);
  const goals = q.data ?? [];
  const titleOf = (id?: UUID | null) => goals.find((g) => g.id === id)?.title ?? '—';

  const doCascade = async () => {
    if (!cascading) return;
    try {
      const r = await cascade.mutateAsync({ id: cycle.id, goalId: cascading.id, weight });
      fb.done(ta('goals.cascaded', { count: r.cascaded }));
      setCascading(null);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <>
      {canUpdate && (
        <Space style={{ marginBottom: 12 }}>
          <Button type="primary" onClick={() => setAdding(true)}>
            {ta('goals.add')}
          </Button>
        </Space>
      )}
      <DataTable<GoalView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: ta('goals.empty') }}
        columns={[
          { title: ta('goals.level'), dataIndex: 'goalLevel', render: (v: string) => ta(`goalLevels.${v}`, { defaultValue: v }) },
          { title: ta('goals.orgUnit'), dataIndex: 'orgUnitId', render: (v: UUID | null) => (v ? <OrgUnitName id={v} /> : '—') },
          { title: ta('goals.kind'), dataIndex: 'goalKind', render: (v: string) => ta(`goalKinds.${v}`, { defaultValue: v }) },
          { title: ta('goals.title'), dataIndex: 'title' },
          { title: ta('goals.parent'), dataIndex: 'parentGoalId', render: (v: UUID | null) => (v ? titleOf(v) : '—') },
          { title: ta('goals.target'), key: 'target', align: 'right', render: (_, g) => (g.targetValue == null ? '—' : `${g.targetValue} ${g.unit ?? ''}`) },
          { title: ta('goals.weight'), dataIndex: 'weight', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, g) =>
              canUpdate && g.goalLevel === 'ORG_UNIT' ? (
                <Button
                  type="link"
                  size="small"
                  onClick={() => {
                    setWeight(g.weight ?? null);
                    setCascading(g);
                  }}
                >
                  {ta('goals.cascade')}
                </Button>
              ) : null,
          },
        ]}
      />
      <Modal
        open={!!cascading}
        title={ta('goals.cascadeTitle', { title: cascading?.title ?? '' })}
        okText={ta('goals.cascade')}
        onOk={() => void doCascade()}
        confirmLoading={cascade.isPending}
        onCancel={() => setCascading(null)}
      >
        <p>{ta('goals.cascadeHint')}</p>
        <InputNumber
          aria-label={ta('goals.weight')}
          min={0}
          max={100}
          addonAfter="%"
          value={weight}
          onChange={(v) => setWeight(v ?? null)}
          placeholder={ta('goals.weight')}
        />
      </Modal>
      <AddCycleGoalDrawer cycle={cycle} goals={goals} open={adding} onClose={() => setAdding(false)} />
    </>
  );
}

interface CycleGoalForm {
  goalLevel: 'COMPANY' | 'ORG_UNIT';
  orgUnitId?: UUID;
  parentGoalId?: UUID;
  kpiId?: UUID;
  goalKind: GoalKind;
  title: string;
  description?: string;
  unit?: string;
  targetValue?: number | null;
  weight?: number | null;
}

function AddCycleGoalDrawer({ cycle, goals, open, onClose }: { cycle: CycleView; goals: GoalView[]; open: boolean; onClose: () => void }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CycleGoalForm>();
  const add = useAddCycleGoal();
  const kpis = useKpis(open);
  const level = Form.useWatch('goalLevel', form);
  const kind = Form.useWatch('goalKind', form);

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    add.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: CycleGoalForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await add.mutateAsync({
        id: cycle.id,
        body: {
          goalLevel: v.goalLevel,
          orgUnitId: v.goalLevel === 'ORG_UNIT' ? (v.orgUnitId ?? null) : null,
          parentGoalId: v.parentGoalId ?? null,
          kpiId: v.kpiId ?? null,
          goalKind: v.goalKind,
          title: v.title.trim(),
          description: v.description?.trim() || null,
          unit: v.unit?.trim() || null,
          targetValue: v.targetValue ?? null,
          weight: v.weight ?? null,
        },
      });
      fb.done(ta('goals.added'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: ta('cycles.required') }];
  const parents = goals.filter((g) => (level === 'COMPANY' ? g.goalLevel === 'COMPANY' : true) && (kind !== 'KEY_RESULT' || g.goalKind === 'OBJECTIVE'));
  return (
    <FormDrawer open={open} onClose={onClose} title={ta('goals.add')} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form form={form} layout="vertical" initialValues={{ goalLevel: 'COMPANY', goalKind: 'KPI' }}>
        <Form.Item name="goalLevel" label={ta('goals.level')} rules={required}>
          <Select options={['COMPANY', 'ORG_UNIT'].map((x) => ({ value: x, label: ta(`goalLevels.${x}`) }))} />
        </Form.Item>
        {level === 'ORG_UNIT' && (
          <Form.Item name="orgUnitId" label={ta('goals.orgUnit')} rules={required}>
            <OrgUnitSelect legalEntityId={cycle.legalEntityId} />
          </Form.Item>
        )}
        <Form.Item name="goalKind" label={ta('goals.kind')} rules={required}>
          <Select options={GOAL_KINDS.map((x) => ({ value: x, label: ta(`goalKinds.${x}`) }))} />
        </Form.Item>
        <Form.Item name="parentGoalId" label={ta('goals.parent')} rules={kind === 'KEY_RESULT' ? required : []}>
          <Select allowClear options={parents.map((g) => ({ value: g.id, label: g.title }))} />
        </Form.Item>
        <Form.Item name="kpiId" label={ta('goals.kpi')}>
          <Select
            allowClear
            showSearch
            optionFilterProp="label"
            loading={kpis.isLoading}
            options={(kpis.data ?? []).filter((k) => k.active).map((k) => ({ value: k.id, label: `${k.code} – ${k.name}` }))}
            onChange={(id: UUID | undefined) => {
              const k = kpis.data?.find((x) => x.id === id);
              if (k && !form.getFieldValue('title')) form.setFieldsValue({ title: k.name, unit: k.unit ?? undefined, weight: k.defaultWeight ?? undefined });
            }}
          />
        </Form.Item>
        <Form.Item name="title" label={ta('goals.title')} rules={[...required, { max: 300 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="description" label={ta('kpis.description')}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Space>
          <Form.Item name="targetValue" label={ta('goals.target')}>
            <InputNumber />
          </Form.Item>
          <Form.Item name="unit" label={ta('kpis.unit')}>
            <Input />
          </Form.Item>
          <Form.Item name="weight" label={ta('goals.weight')}>
            <InputNumber min={0} max={100} addonAfter="%" />
          </Form.Item>
        </Space>
      </Form>
    </FormDrawer>
  );
}

function Calibration({ cycle, template }: { cycle: CycleView; template?: TemplateView }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const dist = useDistribution(cycle.id);
  const sessions = useCalibrationSessions(cycle.id);
  const close = useCloseSession();
  const [opening, setOpening] = useState(false);
  const d = dist.data;
  const guide = new Map((template?.ratingScale ?? []).map((b) => [b.code, b.guidePct]));

  const doClose = async (s: CalibrationSession) => {
    try {
      await close.mutateAsync({ sessionId: s.id });
      fb.done(ta('calibration.sessionClosed'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Space direction="vertical" style={{ width: '100%' }} size="large">
      <Card size="small" title={ta('calibration.distribution')}>
        {dist.error ? <ProblemAlert error={dist.error} /> : null}
        {d && (
          <>
            <Space size="large" wrap>
              <Statistic title={ta('calibration.total')} value={d.total} />
              {Object.entries(d.counts).map(([code, n]) => (
                <Statistic
                  key={code}
                  title={code}
                  value={n}
                  suffix={guide.get(code) != null ? ` / ${ta('calibration.guide')} ${guide.get(code)}%` : undefined}
                />
              ))}
            </Space>
            {d.deviations.length > 0 && (
              <Alert
                style={{ marginTop: 12 }}
                type="warning"
                showIcon
                message={ta('calibration.deviations')}
                description={d.deviations.map((x) => (
                  <div key={x.ratingCode}>{ta('calibration.deviation', { code: x.ratingCode, actual: x.actualPct, guide: x.guidePct })}</div>
                ))}
              />
            )}
          </>
        )}
      </Card>
      <Card
        size="small"
        title={ta('calibration.sessions')}
        extra={
          cycle.phase === 'CALIBRATION' ? (
            <Button size="small" onClick={() => setOpening(true)}>
              {ta('calibration.openSession')}
            </Button>
          ) : null
        }
      >
        <DataTable<CalibrationSession>
          data={sessions.data}
          isLoading={sessions.isLoading}
          error={sessions.error}
          locale={{ emptyText: ta('calibration.noSessions') }}
          columns={[
            { title: ta('calibration.sessionName'), dataIndex: 'name' },
            { title: ta('calibration.sessionDate'), dataIndex: 'sessionDate', render: (v: string) => formatDate(v) },
            { title: ta('goals.orgUnit'), dataIndex: 'orgUnitId', render: (v: UUID | null) => (v ? <OrgUnitName id={v} /> : '—') },
            { title: ta('calibration.participants'), dataIndex: 'participants', render: (v: string | null) => v ?? '—' },
            { title: t('field.status'), dataIndex: 'status', render: (v: string) => <Tag color={v === 'OPEN' ? 'blue' : 'default'}>{ta(`sessionStatuses.${v}`)}</Tag> },
            {
              title: t('field.actions'),
              key: 'actions',
              render: (_, s) =>
                s.status === 'OPEN' ? (
                  <ConfirmButton type="link" size="small" onConfirm={() => doClose(s)}>
                    {ta('calibration.closeSession')}
                  </ConfirmButton>
                ) : null,
            },
          ]}
        />
      </Card>
      <OpenSessionDrawer cycle={cycle} open={opening} onClose={() => setOpening(false)} />
    </Space>
  );
}

interface SessionForm {
  name: string;
  orgUnitId?: UUID;
  sessionDate?: Dayjs | null;
  participants?: string;
  notes?: string;
}

function OpenSessionDrawer({ cycle, open, onClose }: { cycle: CycleView; open: boolean; onClose: () => void }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<SessionForm>();
  const openSession = useOpenSession();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    openSession.reset();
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
      await openSession.mutateAsync({
        id: cycle.id,
        body: {
          name: v.name.trim(),
          orgUnitId: v.orgUnitId ?? null,
          sessionDate: toIsoDate(v.sessionDate),
          participants: v.participants?.trim() || null,
          notes: v.notes?.trim() || null,
        },
      });
      fb.done(ta('calibration.sessionOpened'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={ta('calibration.openSession')}
      onSubmit={() => void submit()}
      submitting={openSession.isPending}
      error={openSession.error}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="name" label={ta('calibration.sessionName')} rules={[{ required: true, message: ta('cycles.required') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="orgUnitId" label={ta('goals.orgUnit')}>
          <OrgUnitSelect legalEntityId={cycle.legalEntityId} />
        </Form.Item>
        <Form.Item name="sessionDate" label={ta('calibration.sessionDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="participants" label={ta('calibration.participants')}>
          <Input />
        </Form.Item>
        <Form.Item name="notes" label={ta('calibration.notes')}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
