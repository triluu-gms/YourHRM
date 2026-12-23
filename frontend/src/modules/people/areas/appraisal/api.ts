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

/** `AppraisalConfigService.TemplateView` (fields used here). */
export interface TemplateView {
  id: UUID;
  code: string;
  name: string;
  templateType: string;
  active: boolean;
}

/** `AppraisalRecords.AppraisalView` (fields used here). */
export interface AppraisalView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  appraisalType: string;
  cycleCode?: string | null;
  periodStart: ISODate;
  periodEnd: ISODate;
  status: string;
  goalsStatus?: string | null;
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

export const appraisalApi = {
  cycles: () => http.get<CycleView[]>('/people/appraisal-cycles'),
  templates: () => http.get<TemplateView[]>('/people/appraisal-templates'),
  createCycle: (body: CycleInput) => http.post<CycleView>('/people/appraisal-cycles', body),
  launch: (id: UUID, version: number) => http.post<Launched>(`/people/appraisal-cycles/${id}/launch`, { version }),
  advance: (id: UUID, phase: CyclePhase, version: number) =>
    http.post<CycleView>(`/people/appraisal-cycles/${id}/phase`, { phase, version }),
  myAppraisals: () => http.get<AppraisalView[]>('/people/me/appraisals'),
  acknowledge: (id: UUID, comment?: string) => http.post<AppraisalView>(`/people/me/appraisals/${id}/acknowledge`, { comment }),
};
