import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** `CyclePhase`: a cycle moves forward only (or is cancelled). */
export const CYCLE_PHASES = [
  'PLANNING',
  'GOAL_SETTING',
  'MID_REVIEW',
  'SELF_REVIEW',
  'MANAGER_REVIEW',
  'CALIBRATION',
  'CLOSED',
  'CANCELLED',
] as const;
export type CyclePhase = (typeof CYCLE_PHASES)[number];
export const CYCLE_TYPES = ['ANNUAL', 'SEMI_ANNUAL', 'QUARTERLY', 'MONTHLY_KPI'] as const;

/** The phases a cycle may move to next (forward; CLOSED goes through the finalisation). */
export function nextPhases(phase: CyclePhase): CyclePhase[] {
  if (phase === 'CLOSED' || phase === 'CANCELLED' || phase === 'PLANNING') return [];
  const i = CYCLE_PHASES.indexOf(phase);
  return CYCLE_PHASES.slice(i + 1, CYCLE_PHASES.indexOf('CLOSED')) as CyclePhase[];
}

/** `AppraisalRecords.CycleView`. */
export interface CycleView {
  id: UUID;
  legalEntityId?: UUID | null;
  code: string;
  name: string;
  cycleType: string;
  periodStart: ISODate;
  periodEnd: ISODate;
  templateId: UUID;
  phase: CyclePhase;
  goalSettingDue?: ISODate | null;
  selfReviewDue?: ISODate | null;
  managerReviewDue?: ISODate | null;
  midReviewDue?: ISODate | null;
  calibrationDue?: ISODate | null;
  peerReviewEnabled?: boolean;
  launchedAt?: ISOInstant | null;
  finalisedAt?: ISOInstant | null;
  appraisalCount: number;
  version: number;
}

/** `AppraisalCycleService.CycleInput` (population: `{orgUnitIds:[...]}`, empty = everyone in scope). */
export interface CycleInput {
  code: string;
  name: string;
  cycleType: string;
  periodStart: ISODate;
  periodEnd: ISODate;
  templateId: UUID;
  legalEntityId?: UUID | null;
  goalSettingDue?: ISODate | null;
  selfReviewDue?: ISODate | null;
  managerReviewDue?: ISODate | null;
}

export const TEMPLATE_TYPES = ['KPI', 'OKR', 'COMPETENCY', 'MIXED', 'PROBATION'] as const;
export const KPI_DIRECTIONS = ['HIGHER_BETTER', 'LOWER_BETTER', 'TARGET'] as const;
export const GOAL_KINDS = ['KPI', 'OBJECTIVE', 'KEY_RESULT'] as const;
export type GoalKind = (typeof GOAL_KINDS)[number];

/** `AppraisalForm.Competency`. */
export interface Competency {
  code: string;
  name: string;
  weight?: number | null;
}

/** `AppraisalForm.RatingBand` (`guidePct`: expected share of the population, for calibration). */
export interface RatingBand {
  code: string;
  name: string;
  minScore: number;
  guidePct?: number | null;
}

/** `AppraisalConfigService.TemplateView`. */
export interface TemplateView {
  id: UUID;
  code: string;
  name: string;
  templateType: string;
  goalWeight?: number;
  competencyWeight?: number;
  scoreMax?: number;
  competencies?: Competency[];
  ratingScale?: RatingBand[];
  active: boolean;
  version?: number;
}

/** `AppraisalConfigService.TemplateInput` (the code is fixed after creation). */
export interface TemplateInput {
  code: string;
  name: string;
  templateType: string;
  goalWeight: number;
  competencyWeight: number;
  scoreMax: number;
  competencies: Competency[];
  ratingScale: RatingBand[];
  active: boolean;
  version?: number | null;
}

/** `AppraisalConfigService.KpiView`. */
export interface KpiView {
  id: UUID;
  code: string;
  name: string;
  description?: string | null;
  category?: string | null;
  unit?: string | null;
  direction: string;
  defaultWeight?: number | null;
  active: boolean;
  version: number;
}

/** `AppraisalService.EssKpi`: an active KPI as the employee sees it (PPL-P2C-05). */
export interface EssKpi {
  id: UUID;
  code: string;
  name: string;
  description?: string | null;
  unit?: string | null;
  category?: string | null;
}

/** The four permissions that read an appraisal, each in its own data scope (PPL-P2C-05). */
export const APPRAISAL_READ = ['hr.appraisal.view', 'hr.appraisal.update', 'hr.appraisal.review', 'hr.appraisal.calibrate'];

export interface KpiInput {
  code: string;
  name: string;
  description?: string | null;
  category?: string | null;
  unit?: string | null;
  direction: string;
  defaultWeight?: number | null;
  active: boolean;
  version?: number | null;
}

export const APPRAISAL_STATUSES = ['DRAFT', 'SELF_REVIEW', 'MANAGER_REVIEW', 'CALIBRATION', 'FINALISED', 'CANCELLED'] as const;

/** `AppraisalRecords.AppraisalView` (fields used here). */
export interface AppraisalView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  appraisalType: string;
  cycleId?: UUID | null;
  templateId?: UUID;
  contractId?: UUID | null;
  reviewerEmploymentId?: UUID | null;
  proposedRatingCode?: string | null;
  recommendation?: string | null;
  calibrationReason?: string | null;
  employeeComment?: string | null;
  cycleCode?: string | null;
  periodStart: ISODate;
  periodEnd: ISODate;
  status: string;
  goalsStatus?: string | null;
  /** The reason of the last goal reopen (PPL-P2C-08). */
  goalsReopenReason?: string | null;
  /** PPL-P2C-06: peer average (reference only, never scored) and peer counts; empty for the employee. */
  peerAverage?: number | null;
  peersSubmitted?: number;
  peersInvited?: number;
  selfScore?: number | null;
  managerScore?: number | null;
  score?: number | null;
  ratingCode?: string | null;
  finalisedAt?: ISOInstant | null;
  acknowledgedAt?: ISOInstant | null;
  version: number;
}

export interface Launched {
  cycle: CycleView;
  created: number;
  skippedExisting: number;
}

/** `AppraisalRecords.GoalView`. */
export interface GoalView {
  id: UUID;
  cycleId?: UUID | null;
  appraisalId?: UUID | null;
  goalLevel: string;
  orgUnitId?: UUID | null;
  parentGoalId?: UUID | null;
  kpiId?: UUID | null;
  goalKind: GoalKind;
  title: string;
  description?: string | null;
  unit?: string | null;
  targetValue?: number | null;
  actualValue?: number | null;
  weight?: number | null;
  progressPct?: number | null;
  sortOrder: number;
  version: number;
  /** PPL-P2C-08: SUPERSEDED goals are kept with their check-ins after a reopen, not scored. */
  status?: 'ACTIVE' | 'SUPERSEDED' | null;
  supersededAt?: ISOInstant | null;
  supersededReason?: string | null;
}

/** A goal that counts (not replaced after a reopen). */
export const isActiveGoal = (g: GoalView) => (g.status ?? 'ACTIVE') === 'ACTIVE';

/** `AppraisalCycleService.GoalInput`: a COMPANY / ORG_UNIT goal of a cycle. */
export interface CycleGoalInput {
  goalLevel: 'COMPANY' | 'ORG_UNIT';
  orgUnitId?: UUID | null;
  parentGoalId?: UUID | null;
  kpiId?: UUID | null;
  goalKind: GoalKind;
  title: string;
  description?: string | null;
  unit?: string | null;
  targetValue?: number | null;
  weight?: number | null;
}

/** `AppraisalService.GoalItem`: one individual goal; a key result names its objective by `parentIndex`. */
export interface GoalItem {
  goalKind: GoalKind;
  title: string;
  description?: string | null;
  kpiId?: UUID | null;
  unit?: string | null;
  targetValue?: number | null;
  weight?: number | null;
  parentGoalId?: UUID | null;
  parentIndex?: number | null;
  sortOrder?: number | null;
  /** The goal it was loaded from: a goal with check-ins sent back unchanged is kept (PPL-P2C-08). */
  id?: UUID | null;
}

/** `AppraisalRecords.CheckinView`. */
export interface CheckinView {
  id: UUID;
  goalId: UUID;
  checkinDate: ISODate;
  actualValue?: number | null;
  progressPct?: number | null;
  comment?: string | null;
  createdAt: ISOInstant;
}

export interface CheckinInput {
  checkinDate?: ISODate | null;
  actualValue?: number | null;
  progressPct?: number | null;
  comment?: string | null;
}

/** `AppraisalRecords.ReviewView`; scores keyed by goal id / competency code. */
export interface ReviewView {
  id: UUID;
  appraisalId: UUID;
  reviewerType: 'SELF' | 'MANAGER' | 'PEER';
  reviewerEmploymentId?: UUID | null;
  reviewerName?: string | null;
  goalScores: Record<string, number>;
  competencyScores: Record<string, number>;
  overallScore?: number | null;
  recommendation?: string | null;
  comment?: string | null;
  status: 'DRAFT' | 'SUBMITTED';
  submittedAt?: ISOInstant | null;
  version: number;
}

/** `AppraisalService.ReviewInput` (`version`: of the existing review, absent on the first save). */
export interface ReviewInput {
  goalScores: Record<string, number>;
  competencyScores: Record<string, number>;
  recommendation?: string | null;
  comment?: string | null;
  version?: number | null;
}

/** `AppraisalService.Detail`. */
export interface AppraisalDetail {
  appraisal: AppraisalView;
  cycle?: CycleView | null;
  template: TemplateView;
  goals: GoalView[];
  checkins: CheckinView[];
  reviews: ReviewView[];
}

export interface Deviation {
  ratingCode: string;
  count: number;
  actualPct: number;
  guidePct: number;
}

/** `AppraisalCycleService.Distribution`. */
export interface Distribution {
  cycleId: UUID;
  total: number;
  counts: Record<string, number>;
  deviations: Deviation[];
}

/** `AppraisalCycleService.SessionView`: a calibration session. */
export interface CalibrationSession {
  id: UUID;
  cycleId: UUID;
  name: string;
  orgUnitId?: UUID | null;
  sessionDate: ISODate;
  participants?: string | null;
  notes?: string | null;
  status: 'OPEN' | 'CLOSED';
}

export interface SessionInput {
  name: string;
  orgUnitId?: UUID | null;
  sessionDate?: ISODate | null;
  participants?: string | null;
  notes?: string | null;
}

export interface CalibrateInput {
  ratingCode: string;
  score?: number | null;
  sessionId?: UUID | null;
  reason?: string | null;
  version: number;
}

export interface Finalised {
  cycle: CycleView;
  finalised: number;
  deviations: Deviation[];
}

/** A row of `GET /people/me/peer-reviews`: a peer review asked of the current user. */
export interface PeerReviewItem {
  reviewId: UUID;
  appraisalId: UUID;
  cycleCode?: string | null;
  periodEnd: ISODate;
  employeeName: string;
  employeeNo: string;
  status: 'DRAFT' | 'SUBMITTED';
  version: number;
}

/** `AppraisalService.PeerGoal`: an approved goal as a peer reads it (no progress). */
export interface PeerGoal {
  id: UUID;
  parentGoalId?: UUID | null;
  goalKind: GoalKind;
  title: string;
  description?: string | null;
  unit?: string | null;
  targetValue?: number | null;
  weight?: number | null;
}

/** `AppraisalService.PeerReviewContext` (PPL-P2C-06): the minimum a peer needs; no scores, ratings or check-ins. */
export interface PeerReviewContext {
  reviewId: UUID;
  appraisalId: UUID;
  employeeNo: string;
  employeeName: string;
  jobTitle?: string | null;
  orgUnit?: string | null;
  cycleCode?: string | null;
  cycleName?: string | null;
  periodStart: ISODate;
  periodEnd: ISODate;
  selfReviewDue?: ISODate | null;
  managerReviewDue?: ISODate | null;
  appraisalStatus: string;
  template: TemplateView;
  goals: PeerGoal[];
  review: ReviewView;
}

/** Who edits an appraisal: the line manager / HR (`/people/appraisals`) or the employee (`/people/me/appraisals`). */
export type AppraisalActor = 'MANAGER' | 'SELF';
const base = (actor: AppraisalActor) => (actor === 'SELF' ? '/people/me/appraisals' : '/people/appraisals');
const reviewPath = (actor: AppraisalActor) => (actor === 'SELF' ? 'self-review' : 'manager-review');

/** Turns saved goals back into `GoalItem`s (key results point at their objective by position). */
export function toGoalItems(all: GoalView[]): GoalItem[] {
  const goals = all.filter(isActiveGoal);
  const index = new Map(goals.map((g, i) => [g.id, i]));
  return goals.map((g, i) => ({
    id: g.id,
    goalKind: g.goalKind,
    title: g.title,
    description: g.description ?? null,
    kpiId: g.kpiId ?? null,
    unit: g.unit ?? null,
    targetValue: g.targetValue ?? null,
    weight: g.goalKind === 'KEY_RESULT' ? null : (g.weight ?? null),
    parentGoalId: g.goalKind === 'KEY_RESULT' ? null : (g.parentGoalId ?? null),
    parentIndex: g.goalKind === 'KEY_RESULT' && g.parentGoalId ? (index.get(g.parentGoalId) ?? null) : null,
    sortOrder: i,
  }));
}

export const appraisalApi = {
  cycles: () => http.get<CycleView[]>('/people/appraisal-cycles'),
  templates: () => http.get<TemplateView[]>('/people/appraisal-templates'),
  createTemplate: (body: TemplateInput) => http.post<TemplateView>('/people/appraisal-templates', body),
  updateTemplate: (id: UUID, body: TemplateInput) => http.put<TemplateView>(`/people/appraisal-templates/${id}`, body),
  kpis: (activeOnly?: boolean) => http.get<KpiView[]>(`/people/kpis${activeOnly ? '?activeOnly=true' : ''}`),
  createKpi: (body: KpiInput) => http.post<KpiView>('/people/kpis', body),
  updateKpi: (id: UUID, body: KpiInput) => http.put<KpiView>(`/people/kpis/${id}`, body),
  cycle: (id: UUID) => http.get<CycleView>(`/people/appraisal-cycles/${id}`),
  cancelCycle: (id: UUID, version: number) => http.post<CycleView>(`/people/appraisal-cycles/${id}/cancel`, { version }),
  cycleAppraisals: (id: UUID) => http.get<AppraisalView[]>(`/people/appraisal-cycles/${id}/appraisals`),
  cycleGoals: (id: UUID) => http.get<GoalView[]>(`/people/appraisal-cycles/${id}/goals`),
  addCycleGoal: (id: UUID, body: CycleGoalInput) => http.post<GoalView>(`/people/appraisal-cycles/${id}/goals`, body),
  cascade: (id: UUID, goalId: UUID, weight?: number | null) =>
    http.post<{ cascaded: number }>(`/people/appraisal-cycles/${id}/goals/${goalId}/cascade`, { weight: weight ?? null }),
  distribution: (id: UUID) => http.get<Distribution>(`/people/appraisal-cycles/${id}/distribution`),
  sessions: (id: UUID) => http.get<CalibrationSession[]>(`/people/appraisal-cycles/${id}/calibration-sessions`),
  openSession: (id: UUID, body: SessionInput) =>
    http.post<CalibrationSession>(`/people/appraisal-cycles/${id}/calibration-sessions`, body),
  closeSession: (sessionId: UUID, notes?: string | null) =>
    http.post<CalibrationSession>(`/people/appraisal-cycles/calibration-sessions/${sessionId}/close`, { notes: notes ?? null }),
  calibrate: (appraisalId: UUID, body: CalibrateInput) =>
    http.post<AppraisalView>(`/people/appraisal-cycles/appraisals/${appraisalId}/calibrate`, body),
  finaliseCycle: (id: UUID, version: number) => http.post<Finalised>(`/people/appraisal-cycles/${id}/finalise`, { version }),
  team: (includeClosed: boolean) => http.get<AppraisalView[]>(`/people/appraisals/team${includeClosed ? '?includeClosed=true' : ''}`),
  detail: (actor: AppraisalActor, id: UUID) => http.get<AppraisalDetail>(`${base(actor)}/${id}`),
  saveGoals: (actor: AppraisalActor, id: UUID, goals: GoalItem[], version: number) =>
    http.put<GoalView[]>(`${base(actor)}/${id}/goals`, { goals, version }),
  submitGoals: (actor: AppraisalActor, id: UUID, version: number) =>
    http.post<AppraisalView>(`${base(actor)}/${id}/goals/submit`, { version }),
  checkin: (actor: AppraisalActor, id: UUID, goalId: UUID, body: CheckinInput) =>
    http.post<GoalView>(`${base(actor)}/${id}/goals/${goalId}/checkins`, body),
  saveReview: (actor: AppraisalActor, id: UUID, body: ReviewInput) =>
    http.put<ReviewView>(`${base(actor)}/${id}/${reviewPath(actor)}`, body),
  submitReview: (actor: AppraisalActor, id: UUID, body: ReviewInput) =>
    http.post<ReviewView>(`${base(actor)}/${id}/${reviewPath(actor)}/submit`, body),
  /** PPL-P2C-08: the line manager / HR reopens submitted or approved goals, with a reason. */
  reopenGoals: (id: UUID, reason: string, version: number) =>
    http.post<AppraisalView>(`/people/appraisals/${id}/goals/reopen`, { reason, version }),
  addPeers: (id: UUID, employmentIds: UUID[]) => http.post<ReviewView[]>(`/people/appraisals/${id}/peer-reviewers`, { employmentIds }),
  /** PPL-P2C-06: withdraws a peer request not yet submitted. */
  removePeer: (id: UUID, reviewId: UUID) => http.delete<void>(`/people/appraisals/${id}/peer-reviewers/${reviewId}`),
  myPeerReviews: () => http.get<PeerReviewItem[]>('/people/me/peer-reviews'),
  myPeerReview: (reviewId: UUID) => http.get<PeerReviewContext>(`/people/me/peer-reviews/${reviewId}`),
  savePeerReview: (appraisalId: UUID, body: ReviewInput, submit: boolean) =>
    submit
      ? http.post<ReviewView>(`/people/me/appraisals/${appraisalId}/peer-review/submit`, body)
      : http.put<ReviewView>(`/people/me/appraisals/${appraisalId}/peer-review`, body),
  cancelAppraisal: (id: UUID, version: number) => http.post<AppraisalView>(`/people/appraisals/${id}/cancel`, { version }),
  finaliseProbation: (id: UUID, version: number) => http.post<AppraisalView>(`/people/appraisals/${id}/finalise`, { version }),
  createCycle: (body: CycleInput) => http.post<CycleView>('/people/appraisal-cycles', body),
  launch: (id: UUID, version: number) => http.post<Launched>(`/people/appraisal-cycles/${id}/launch`, { version }),
  advance: (id: UUID, phase: CyclePhase, version: number) =>
    http.post<CycleView>(`/people/appraisal-cycles/${id}/phase`, { phase, version }),
  myAppraisals: () => http.get<AppraisalView[]>('/people/me/appraisals'),
  /** PPL-P2C-05: active KPIs and the company / own-unit goals of the cycle, for the employee's goal proposal. */
  myKpis: () => http.get<EssKpi[]>('/people/me/kpis'),
  myCycleGoals: (id: UUID) => http.get<GoalView[]>(`/people/me/appraisals/${id}/cycle-goals`),
  acknowledge: (id: UUID, comment?: string) => http.post<AppraisalView>(`/people/me/appraisals/${id}/acknowledge`, { comment }),
};
