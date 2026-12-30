import { useEffect, useState } from 'react';
import { Button, Card, DatePicker, Divider, Form, Input, InputNumber, Modal, Progress, Radio, Select, Space, Tag, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, PageHeader, ProblemAlert, useFeedback, type Crumb } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime } from '@/shared/format';
import { applyFieldErrors, EmployeeSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import {
  APPRAISAL_READ,
  GOAL_KINDS,
  isActiveGoal,
  toGoalItems,
  type AppraisalActor,
  type AppraisalDetail,
  type CheckinView,
  type GoalItem,
  type GoalView,
  type ReviewView,
} from './api';
import {
  useAddPeers,
  useAppraisalDetail,
  useCancelAppraisal,
  useCheckin,
  useCycleGoals,
  useFinaliseProbation,
  useKpis,
  useMyCycleGoals,
  useMyKpis,
  useRemovePeer,
  useReopenGoals,
  useReview,
  useSaveGoals,
  useSubmitGoals,
} from './queries';
import { APPRAISAL_NS } from './i18n';
import { AppraisalStatusTag } from './AppraisalStatusTag';

/** Goals may change while they are DRAFT / RETURNED and the appraisal is not yet in review (probation: any open state). */
export function goalsEditable(d: AppraisalDetail): boolean {
  const a = d.appraisal;
  if (a.status === 'FINALISED' || a.status === 'CANCELLED') return false;
  if (!['DRAFT', 'RETURNED'].includes(a.goalsStatus ?? '')) return false;
  return a.appraisalType === 'PROBATION' || a.status === 'DRAFT';
}

/**
 * PPL-P2C-08: the line manager / HR reopens submitted or approved goals of a cycle appraisal in GOAL_SETTING /
 * MID_REVIEW (appraisal still DRAFT), or of a probation appraisal before the manager review is submitted.
 */
export function goalsReopenable(d: AppraisalDetail): boolean {
  const a = d.appraisal;
  if (a.status === 'FINALISED' || a.status === 'CANCELLED') return false;
  if (!['SUBMITTED', 'APPROVED'].includes(a.goalsStatus ?? '')) return false;
  if (a.appraisalType === 'PROBATION') return !d.reviews.some((r) => r.reviewerType === 'MANAGER' && r.status === 'SUBMITTED');
  return a.status === 'DRAFT' && ['GOAL_SETTING', 'MID_REVIEW'].includes(d.cycle?.phase ?? '');
}

/** PPL-P2C-06: peers are named on a cycle appraisal with peer reviews, from goal setting to the end of the manager review. */
export function peersAssignable(d: AppraisalDetail): boolean {
  const a = d.appraisal;
  if (a.appraisalType === 'PROBATION' || !d.cycle?.peerReviewEnabled) return false;
  if (['FINALISED', 'CANCELLED', 'CALIBRATION'].includes(a.status)) return false;
  return ['GOAL_SETTING', 'MID_REVIEW', 'SELF_REVIEW', 'MANAGER_REVIEW'].includes(d.cycle.phase ?? '');
}

/** The review this actor writes is open: SELF in the self-review phase, MANAGER in the manager-review phase (probation: while open). */
export function reviewOpen(d: AppraisalDetail, actor: AppraisalActor): boolean {
  const a = d.appraisal;
  if (['FINALISED', 'CANCELLED', 'CALIBRATION'].includes(a.status)) return false;
  if (a.appraisalType === 'PROBATION') return true;
  return a.status === (actor === 'SELF' ? 'SELF_REVIEW' : 'MANAGER_REVIEW');
}

/**
 * One appraisal (BR-PPL-091/092/094), for its line manager / HR (`actor = MANAGER`) or the employee (`SELF`):
 * individual goals (set, submit), progress check-ins, the self or manager review with scores per goal and
 * competency, other reviews (manager side), peer reviewers, cancellation and the probation finalisation.
 */
export function AppraisalDetailView({ actor, appraisalId, breadcrumb }: { actor: AppraisalActor; appraisalId: UUID; breadcrumb: Crumb[] }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const q = useAppraisalDetail(actor, appraisalId);
  const canUpdate = usePermission(P.APPRAISAL_UPDATE);
  const cancel = useCancelAppraisal();
  const finalise = useFinaliseProbation();
  const [peers, setPeers] = useState(false);
  const d = q.data;

  if (q.error) return <ProblemAlert error={q.error} />;
  if (!d) return null;
  const a = d.appraisal;
  const closed = a.status === 'FINALISED' || a.status === 'CANCELLED';
  const hr = actor === 'MANAGER' && canUpdate;

  const run = async (fn: () => Promise<unknown>, msg: string) => {
    try {
      await fn();
      fb.done(msg);
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={`${a.employeeNo} – ${a.employeeName}`}
        subTitle={a.cycleCode ?? ta(`types.${a.appraisalType}`, { defaultValue: a.appraisalType })}
        breadcrumb={[...breadcrumb, { label: a.cycleCode ?? a.employeeNo }]}
        extra={
          actor === 'MANAGER' && !closed ? (
            <Space>
              {peersAssignable(d) && (
                <Button onClick={() => setPeers(true)}>{ta('detail.addPeers')}</Button>
              )}
              {hr && a.appraisalType === 'PROBATION' && (
                <ConfirmButton type="primary" title={ta('detail.finaliseConfirm')} onConfirm={() => run(() => finalise.mutateAsync({ id: a.id, version: a.version }), ta('detail.finalised'))}>
                  {ta('detail.finalise')}
                </ConfirmButton>
              )}
              {hr && (
                <ConfirmButton danger title={ta('detail.cancelConfirm')} onConfirm={() => run(() => cancel.mutateAsync({ id: a.id, version: a.version }), ta('detail.cancelled'))}>
                  {ta('detail.cancel')}
                </ConfirmButton>
              )}
            </Space>
          ) : null
        }
      />
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: ta('cycles.period'), value: `${formatDate(a.periodStart)} – ${formatDate(a.periodEnd)}` },
          { label: ta('cycles.phase'), value: <AppraisalStatusTag status={a.status} /> },
          { label: ta('mine.goals'), value: a.goalsStatus ? <Tag>{ta(`goalsStatuses.${a.goalsStatus}`, { defaultValue: a.goalsStatus })}</Tag> : null },
          { label: ta('cycles.template'), value: `${d.template.code} – ${d.template.name}` },
          { label: ta('mine.selfScore'), value: a.selfScore },
          { label: ta('team.managerScore'), value: a.managerScore, hideEmpty: actor === 'SELF' },
          { label: ta('team.proposedRating'), value: a.proposedRatingCode, hideEmpty: actor === 'SELF' },
          {
            label: ta('peer.average'),
            value: actor === 'MANAGER' && (a.peersInvited ?? 0) > 0 ? ta('peer.averageValue', { average: a.peerAverage ?? '—', submitted: a.peersSubmitted ?? 0, invited: a.peersInvited ?? 0 }) : null,
            hideEmpty: true,
          },
          { label: ta('mine.score'), value: a.score, hideEmpty: true },
          { label: ta('mine.rating'), value: a.ratingCode ? <Tag color="green">{a.ratingCode}</Tag> : null, hideEmpty: true },
          { label: ta('detail.recommendation'), value: a.recommendation ? ta(`recommendations.${a.recommendation}`) : null, hideEmpty: true },
          { label: ta('calibration.reason'), value: a.calibrationReason, hideEmpty: true },
          { label: ta('detail.employeeComment'), value: a.employeeComment, hideEmpty: true },
        ]}
      />
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <GoalsCard actor={actor} detail={d} />
        <ReviewCard actor={actor} detail={d} />
        {actor === 'MANAGER' && <OtherReviews detail={d} />}
      </Space>
      <PeersModal appraisalId={a.id} open={peers} onClose={() => setPeers(false)} />
    </div>
  );
}

function GoalsCard({ actor, detail }: { actor: AppraisalActor; detail: AppraisalDetail }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const a = detail.appraisal;
  const submit = useSubmitGoals(actor);
  const [editing, setEditing] = useState(false);
  const [checkingIn, setCheckingIn] = useState<GoalView | null>(null);
  const [reopening, setReopening] = useState(false);
  const editable = goalsEditable(detail);
  const reopenable = actor === 'MANAGER' && goalsReopenable(detail);
  const active = detail.goals.filter(isActiveGoal);
  const superseded = detail.goals.filter((g) => !isActiveGoal(g));
  const closed = a.status === 'FINALISED' || a.status === 'CANCELLED';
  const titleOf = (id: UUID) => detail.goals.find((g) => g.id === id)?.title ?? '';

  const doSubmit = async () => {
    try {
      await submit.mutateAsync({ id: a.id, version: a.version });
      fb.done(actor === 'SELF' ? ta('detail.goalsSubmitted') : ta('detail.goalsApproved'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Card
      size="small"
      title={ta('detail.goals')}
      extra={
        reopenable ? (
          <Button size="small" onClick={() => setReopening(true)}>
            {ta('detail.reopenGoals')}
          </Button>
        ) : editable ? (
          <Space>
            <Button size="small" onClick={() => setEditing(true)}>
              {ta('detail.editGoals')}
            </Button>
            <ConfirmButton size="small" type="primary" title={actor === 'SELF' ? ta('detail.submitGoalsConfirm') : ta('detail.approveGoalsConfirm')} onConfirm={doSubmit}>
              {actor === 'SELF' ? ta('detail.submitGoals') : ta('detail.approveGoals')}
            </ConfirmButton>
          </Space>
        ) : null
      }
    >
      {a.goalsStatus === 'RETURNED' && a.goalsReopenReason && (
        <Typography.Paragraph type="warning">{ta('detail.reopenedWith', { reason: a.goalsReopenReason })}</Typography.Paragraph>
      )}
      <DataTable<GoalView>
        data={active}
        locale={{ emptyText: ta('detail.noGoals') }}
        columns={[
          { title: ta('goals.kind'), dataIndex: 'goalKind', render: (v: string) => ta(`goalKinds.${v}`, { defaultValue: v }) },
          {
            title: ta('goals.title'),
            dataIndex: 'title',
            render: (v: string, g) => (g.goalKind === 'KEY_RESULT' && g.parentGoalId ? `↳ ${v}` : v),
          },
          { title: ta('goals.target'), key: 'target', align: 'right', render: (_, g) => (g.targetValue == null ? '—' : `${g.targetValue} ${g.unit ?? ''}`) },
          { title: ta('goals.actual'), dataIndex: 'actualValue', align: 'right', render: (v: number | null) => v ?? '—' },
          { title: ta('goals.weight'), dataIndex: 'weight', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
          {
            title: ta('goals.progress'),
            dataIndex: 'progressPct',
            render: (v: number | null) => (v == null ? '—' : <Progress percent={Math.min(100, v)} format={() => `${v}%`} size="small" />),
          },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, g) =>
              !closed && isActiveGoal(g) ? (
                <Button type="link" size="small" onClick={() => setCheckingIn(g)}>
                  {ta('detail.checkin')}
                </Button>
              ) : null,
          },
        ]}
      />
      {superseded.length > 0 && (
        <>
          <Divider orientation="left" plain>
            {ta('detail.supersededGoals')}
          </Divider>
          <DataTable<GoalView>
            data={superseded}
            columns={[
              { title: ta('goals.title'), dataIndex: 'title' },
              { title: ta('goals.target'), key: 'target', align: 'right', render: (_, g) => (g.targetValue == null ? '—' : `${g.targetValue} ${g.unit ?? ''}`) },
              { title: ta('goals.actual'), dataIndex: 'actualValue', align: 'right', render: (v: number | null) => v ?? '—' },
              { title: ta('detail.supersededAt'), dataIndex: 'supersededAt', render: (v: string | null) => (v ? formatDateTime(v) : '—') },
              { title: ta('detail.supersededReason'), dataIndex: 'supersededReason', render: (v: string | null) => v ?? '—' },
            ]}
          />
        </>
      )}
      {detail.checkins.length > 0 && (
        <>
          <Divider orientation="left" plain>
            {ta('detail.checkins')}
          </Divider>
          <DataTable<CheckinView>
            data={detail.checkins}
            columns={[
              { title: ta('detail.checkinDate'), dataIndex: 'checkinDate', render: (v: string) => formatDate(v) },
              { title: ta('goals.title'), dataIndex: 'goalId', render: (v: UUID) => titleOf(v) },
              { title: ta('goals.actual'), dataIndex: 'actualValue', align: 'right', render: (v: number | null) => v ?? '—' },
              { title: ta('goals.progress'), dataIndex: 'progressPct', align: 'right', render: (v: number | null) => (v == null ? '—' : `${v}%`) },
              { title: t('field.comment'), dataIndex: 'comment', render: (v: string | null) => v ?? '—' },
            ]}
          />
        </>
      )}
      <GoalsEditor actor={actor} detail={detail} open={editing} onClose={() => setEditing(false)} />
      <CheckinModal actor={actor} appraisalId={a.id} goal={checkingIn} onClose={() => setCheckingIn(null)} />
      <ReopenGoalsModal detail={detail} open={reopening} onClose={() => setReopening(false)} />
    </Card>
  );
}

interface GoalsForm {
  goals: GoalItem[];
}

function GoalsEditor({ actor, detail, open, onClose }: { actor: AppraisalActor; detail: AppraisalDetail; open: boolean; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<GoalsForm>();
  const save = useSaveGoals(actor);
  // PPL-P2C-05: HR / managers read the library with any appraisal permission, the employee through /me/kpis;
  // the company / unit goals of the cycle are offered as parent goals (cascade).
  const self = actor === 'SELF';
  const canKpis = usePermission(...APPRAISAL_READ);
  const libraryKpis = useKpis(open && !self && canKpis);
  const myKpis = useMyKpis(open && self);
  const kpiOptions = self
    ? (myKpis.data ?? []).map((k) => ({ value: k.id, label: `${k.code} – ${k.name}` }))
    : (libraryKpis.data ?? []).filter((k) => k.active).map((k) => ({ value: k.id, label: `${k.code} – ${k.name}` }));
  const cycleId = detail.appraisal.cycleId ?? '';
  const myParents = useMyCycleGoals(detail.appraisal.id, open && self && !!cycleId);
  const cycleParents = useCycleGoals(cycleId, open && !self && !!cycleId && canKpis);
  const parentOptions = ((self ? myParents.data : cycleParents.data) ?? []).map((g) => ({ value: g.id, label: g.title }));
  const goals = Form.useWatch('goals', form) ?? [];

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    form.setFieldsValue({ goals: toGoalItems(detail.goals) });
    save.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    try {
      await form.validateFields();
    } catch {
      return;
    }
    // getFieldsValue(true) keeps the unregistered keys (parentGoalId of a cascaded goal).
    const all = (form.getFieldsValue(true) as GoalsForm).goals ?? [];
    const items: GoalItem[] = all.map((g, i) => ({
      goalKind: g.goalKind,
      title: g.title.trim(),
      description: g.description?.trim() || null,
      kpiId: g.kpiId ?? null,
      unit: g.unit?.trim() || null,
      targetValue: g.targetValue ?? null,
      weight: g.goalKind === 'KEY_RESULT' ? null : (g.weight ?? null),
      parentGoalId: g.goalKind === 'KEY_RESULT' ? null : (g.parentGoalId ?? null),
      parentIndex: g.goalKind === 'KEY_RESULT' ? (g.parentIndex ?? null) : null,
      sortOrder: i,
      id: g.id ?? null,
    }));
    try {
      await save.mutateAsync({ id: detail.appraisal.id, goals: items, version: detail.appraisal.version });
      fb.done(ta('detail.goalsSaved'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const total = goals.filter((g) => g && g.goalKind !== 'KEY_RESULT').reduce((s, g) => s + (Number(g.weight) || 0), 0);
  const required = [{ required: true, message: ta('cycles.required') }];
  return (
    <FormDrawer open={open} onClose={onClose} width={880} title={ta('detail.editGoals')} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
      <Typography.Paragraph type="secondary">{ta('detail.goalsHint', { total })}</Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.List name="goals">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f, i) => {
                const kind = goals[i]?.goalKind;
                const objectives = goals.map((g, j) => ({ g, j })).filter(({ g, j }) => j < i && g?.goalKind === 'OBJECTIVE');
                return (
                  <Card key={f.key} size="small" style={{ marginBottom: 8 }}>
                    <Space wrap align="start">
                      <Form.Item name={[f.name, 'goalKind']} label={ta('goals.kind')} rules={required}>
                        <Select style={{ width: 150 }} options={GOAL_KINDS.map((x) => ({ value: x, label: ta(`goalKinds.${x}`) }))} />
                      </Form.Item>
                      {kind === 'KEY_RESULT' ? (
                        <Form.Item name={[f.name, 'parentIndex']} label={ta('goals.objective')} rules={required}>
                          <Select style={{ width: 220 }} options={objectives.map(({ g, j }) => ({ value: j, label: g.title || `#${j + 1}` }))} />
                        </Form.Item>
                      ) : null}
                      {kpiOptions.length > 0 && (
                        <Form.Item name={[f.name, 'kpiId']} label={ta('goals.kpi')}>
                          <Select aria-label={ta('goals.kpi')} allowClear showSearch optionFilterProp="label" style={{ width: 220 }} options={kpiOptions} />
                        </Form.Item>
                      )}
                      {kind !== 'KEY_RESULT' && parentOptions.length > 0 && (
                        <Form.Item name={[f.name, 'parentGoalId']} label={ta('goals.parent')}>
                          <Select aria-label={ta('goals.parent')} allowClear showSearch optionFilterProp="label" style={{ width: 220 }} options={parentOptions} />
                        </Form.Item>
                      )}
                      <Form.Item name={[f.name, 'title']} label={ta('goals.title')} rules={[...required, { max: 300 }]}>
                        <Input style={{ width: 300 }} />
                      </Form.Item>
                      <Form.Item name={[f.name, 'targetValue']} label={ta('goals.target')}>
                        <InputNumber />
                      </Form.Item>
                      <Form.Item name={[f.name, 'unit']} label={ta('kpis.unit')}>
                        <Input style={{ width: 100 }} />
                      </Form.Item>
                      {kind !== 'KEY_RESULT' && (
                        <Form.Item name={[f.name, 'weight']} label={ta('goals.weight')}>
                          <InputNumber min={0} max={100} addonAfter="%" />
                        </Form.Item>
                      )}
                      <Button type="link" danger style={{ marginTop: 30 }} onClick={() => remove(f.name)}>
                        {t('action.delete')}
                      </Button>
                    </Space>
                  </Card>
                );
              })}
              <Button onClick={() => add({ goalKind: 'KPI', title: '' })}>{ta('detail.addGoal')}</Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

function ReopenGoalsModal({ detail, open, onClose }: { detail: AppraisalDetail; open: boolean; onClose: () => void }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ reason: string }>();
  const reopen = useReopenGoals();

  useEffect(() => {
    if (open) form.resetFields();
  }, [open, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await reopen.mutateAsync({ id: detail.appraisal.id, reason: v.reason.trim(), version: detail.appraisal.version });
      fb.done(ta('detail.goalsReopened'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  return (
    <Modal open={open} title={ta('detail.reopenGoals')} onOk={() => void submit()} okText={ta('detail.reopenGoals')} confirmLoading={reopen.isPending} onCancel={onClose}>
      <Typography.Paragraph type="secondary">{ta('detail.reopenHint')}</Typography.Paragraph>
      <Form form={form} layout="vertical">
        <Form.Item name="reason" label={ta('detail.reopenReason')} rules={[{ required: true, whitespace: true, message: ta('cycles.required') }, { max: 500 }]}>
          <Input.TextArea rows={3} maxLength={500} showCount />
        </Form.Item>
      </Form>
    </Modal>
  );
}

interface CheckinForm {
  checkinDate?: Dayjs | null;
  actualValue?: number | null;
  progressPct?: number | null;
  comment?: string;
}

function CheckinModal({ actor, appraisalId, goal, onClose }: { actor: AppraisalActor; appraisalId: UUID; goal: GoalView | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CheckinForm>();
  const checkin = useCheckin(actor);

  useEffect(() => {
    if (goal) form.resetFields();
  }, [goal, form]);

  const submit = async () => {
    if (!goal) return;
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await checkin.mutateAsync({
        id: appraisalId,
        goalId: goal.id,
        body: { checkinDate: toIsoDate(v.checkinDate), actualValue: v.actualValue ?? null, progressPct: v.progressPct ?? null, comment: v.comment?.trim() || null },
      });
      fb.done(ta('detail.checkedIn'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  return (
    <Modal open={!!goal} title={`${ta('detail.checkin')} – ${goal?.title ?? ''}`} onOk={() => void submit()} okText={t('action.save')} confirmLoading={checkin.isPending} onCancel={onClose}>
      <Form form={form} layout="vertical">
        <Form.Item name="checkinDate" label={ta('detail.checkinDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="actualValue" label={ta('goals.actual')}>
          <InputNumber style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="progressPct" label={ta('goals.progress')} extra={ta('detail.progressHint')}>
          <InputNumber min={0} max={1000} addonAfter="%" style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="comment" label={t('field.comment')}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

interface ReviewForm {
  goalScores?: Record<string, number | null>;
  competencyScores?: Record<string, number | null>;
  recommendation?: string;
  comment?: string;
}

const clean = (m?: Record<string, number | null>) =>
  Object.fromEntries(Object.entries(m ?? {}).filter(([, v]) => v !== null && v !== undefined)) as Record<string, number>;

function ReviewCard({ actor, detail }: { actor: AppraisalActor; detail: AppraisalDetail }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ReviewForm>();
  const review = useReview(actor);
  const a = detail.appraisal;
  const type = actor === 'SELF' ? 'SELF' : 'MANAGER';
  const mine = detail.reviews.find((r) => r.reviewerType === type);
  const open = reviewOpen(detail, actor) && mine?.status !== 'SUBMITTED';
  const scored = detail.goals.filter((g) => isActiveGoal(g) && g.goalKind !== 'KEY_RESULT');
  const tpl = detail.template;
  const max = tpl.scoreMax ?? 5;
  const probationManager = actor === 'MANAGER' && a.appraisalType === 'PROBATION';

  useEffect(() => {
    form.setFieldsValue({
      goalScores: mine?.goalScores ?? {},
      competencyScores: mine?.competencyScores ?? {},
      recommendation: mine?.recommendation ?? undefined,
      comment: mine?.comment ?? undefined,
    });
  }, [mine, form]);

  const send = async (submit: boolean) => {
    const v = submit ? await form.validateFields().catch(() => null) : form.getFieldsValue();
    if (!v) return;
    try {
      await review.mutateAsync({
        id: a.id,
        submit,
        body: {
          goalScores: clean(v.goalScores),
          competencyScores: clean(v.competencyScores),
          recommendation: v.recommendation ?? null,
          comment: v.comment?.trim() || null,
          version: mine?.version ?? null,
        },
      });
      fb.done(submit ? ta('review.submitted') : ta('review.saved'));
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const title = actor === 'SELF' ? ta('review.selfTitle') : ta('review.managerTitle');
  if (!open && !mine) {
    return (
      <Card size="small" title={title}>
        <Typography.Text type="secondary">{actor === 'SELF' ? ta('review.selfNotOpen') : ta('review.managerNotOpen')}</Typography.Text>
      </Card>
    );
  }
  if (!open && mine) return <ReviewReadOnly title={title} review={mine} detail={detail} />;

  const req = [{ required: true, message: ta('cycles.required') }];
  return (
    <Card size="small" title={title}>
      <Form form={form} layout="vertical">
        {(tpl.goalWeight ?? 0) > 0 && scored.length > 0 && (
          <>
            <Divider orientation="left" plain>
              {ta('review.goalScores', { weight: tpl.goalWeight })}
            </Divider>
            {scored.map((g) => (
              <Form.Item key={g.id} name={['goalScores', g.id]} label={g.title} rules={req}>
                <InputNumber aria-label={g.title} min={0} max={max} step={0.5} addonAfter={`/ ${max}`} />
              </Form.Item>
            ))}
          </>
        )}
        {(tpl.competencyWeight ?? 0) > 0 && (tpl.competencies ?? []).length > 0 && (
          <>
            <Divider orientation="left" plain>
              {ta('review.competencyScores', { weight: tpl.competencyWeight })}
            </Divider>
            {(tpl.competencies ?? []).map((c) => (
              <Form.Item key={c.code} name={['competencyScores', c.code]} label={`${c.name}${c.weight != null ? ` (${c.weight}%)` : ''}`} rules={req}>
                <InputNumber aria-label={c.name} min={0} max={max} step={0.5} addonAfter={`/ ${max}`} />
              </Form.Item>
            ))}
          </>
        )}
        {probationManager && (
          <Form.Item name="recommendation" label={ta('detail.recommendation')} rules={req}>
            <Radio.Group options={['PASS', 'FAIL'].map((x) => ({ value: x, label: ta(`recommendations.${x}`) }))} />
          </Form.Item>
        )}
        <Form.Item name="comment" label={t('field.comment')}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Space>
          <Button loading={review.isPending} onClick={() => void send(false)}>
            {ta('review.saveDraft')}
          </Button>
          <ConfirmButton type="primary" loading={review.isPending} title={ta('review.submitConfirm')} onConfirm={() => send(true)}>
            {ta('review.submit')}
          </ConfirmButton>
        </Space>
      </Form>
    </Card>
  );
}

function ReviewReadOnly({ title, review, detail }: { title: string; review: ReviewView; detail: AppraisalDetail }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const goalTitle = (id: string) => detail.goals.find((g) => g.id === id)?.title ?? id;
  const compName = (code: string) => detail.template.competencies?.find((c) => c.code === code)?.name ?? code;
  return (
    <Card size="small" title={`${title}${review.reviewerName ? ` – ${review.reviewerName}` : ''}`} extra={<Tag color={review.status === 'SUBMITTED' ? 'green' : 'default'}>{ta(`reviewStatuses.${review.status}`)}</Tag>}>
      <DescriptionList
        column={1}
        items={[
          ...Object.entries(review.goalScores).map(([k, v]) => ({ label: goalTitle(k), value: v })),
          ...Object.entries(review.competencyScores).map(([k, v]) => ({ label: compName(k), value: v })),
          { label: ta('review.overall'), value: review.overallScore },
          { label: ta('detail.recommendation'), value: review.recommendation ? ta(`recommendations.${review.recommendation}`) : null, hideEmpty: true },
          { label: t('field.comment'), value: review.comment },
          { label: ta('review.submittedAt'), value: formatDateTime(review.submittedAt), hideEmpty: true },
        ]}
      />
    </Card>
  );
}

function OtherReviews({ detail }: { detail: AppraisalDetail }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const remove = useRemovePeer();
  const others = detail.reviews.filter((r) => r.reviewerType !== 'MANAGER');
  if (others.length === 0) return null;
  const closed = ['FINALISED', 'CANCELLED'].includes(detail.appraisal.status);
  const withdraw = async (reviewId: UUID) => {
    try {
      await remove.mutateAsync({ id: detail.appraisal.id, reviewId });
      fb.done(ta('peer.removed'));
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <>
      {others.map((r) => (
        <div key={r.id}>
          <ReviewReadOnly title={`${ta(`reviewerTypes.${r.reviewerType}`)}${r.reviewerType === 'PEER' ? ` (${ta('peer.referenceOnly')})` : ''}`} review={r} detail={detail} />
          {r.reviewerType === 'PEER' && r.status !== 'SUBMITTED' && !closed && (
            <ConfirmButton size="small" danger type="link" title={ta('peer.removeConfirm')} onConfirm={() => withdraw(r.id)}>
              {ta('peer.remove')}
            </ConfirmButton>
          )}
        </div>
      ))}
    </>
  );
}

function PeersModal({ appraisalId, open, onClose }: { appraisalId: UUID; open: boolean; onClose: () => void }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const add = useAddPeers();
  const [ids, setIds] = useState<UUID[]>([]);

  const submit = async () => {
    try {
      await add.mutateAsync({ id: appraisalId, employmentIds: ids });
      fb.done(ta('detail.peersAdded'));
      setIds([]);
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Modal open={open} title={ta('detail.addPeers')} onOk={() => void submit()} okButtonProps={{ disabled: ids.length === 0 }} confirmLoading={add.isPending} onCancel={onClose}>
      <EmployeeSelect mode="multiple" style={{ width: '100%' }} value={ids as unknown as UUID} onChange={(v) => setIds((v as unknown as UUID[]) ?? [])} />
    </Modal>
  );
}
