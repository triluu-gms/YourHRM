import { http, type ISODate, type UUID } from '@/shared/api';

/**
 * Recruitment planning (backend `vn.yourhrm.recruitment.internal.{plan,requisition,opening}`): staffing plans
 * (BR-REC-001..006), requisitions (BR-REC-007..011), openings and postings (BR-REC-013, 016..019) and the planning
 * reports R-01 / R-02. Cost and salary fields are null when the caller lacks the cost / compensation permission.
 */

const BASE = '/recruitment';

// ------------------------------------------------------------------------------------------------ codes

export const PLAN_STATUSES = ['DRAFT', 'PENDING_APPROVAL', 'RETURNED', 'APPROVED', 'SUPERSEDED'] as const;
export const REQUISITION_STATUSES = ['DRAFT', 'PENDING_APPROVAL', 'RETURNED', 'APPROVED', 'ON_HOLD', 'FILLED', 'CLOSED', 'CANCELLED'] as const;
export const REQUISITION_REASONS = ['NEW', 'REPLACEMENT', 'TEMPORARY'] as const;
export const OPENING_STATUSES = ['DRAFT', 'OPEN', 'ON_HOLD', 'FILLED', 'CLOSED', 'CANCELLED'] as const;
export const SALARY_DISPLAYS = ['SHOW_RANGE', 'NEGOTIABLE', 'HIDDEN'] as const;
export const VISIBILITIES = ['PUBLIC', 'INTERNAL', 'REFERRAL_ONLY'] as const;
/** Hiring-team role catalogue (D-rec-int-07, `HiringTeamJson.ROLES`); the server refuses any other code (422 `invalid-team-role`). */
export const HIRING_TEAM_ROLES = ['HIRING_MANAGER', 'RECRUITER', 'INTERVIEWER', 'COORDINATOR'] as const;
export type HiringTeamRole = (typeof HIRING_TEAM_ROLES)[number];
/** `PostingService` channels: internal, manual (recruiter records the URL) and boards (connector port). */
export const CHANNELS = ['CAREER_SITE', 'INTERNAL_BOARD', 'TOPCV', 'VIETNAMWORKS', 'ITVIEC', 'LINKEDIN', 'FACEBOOK', 'EMAIL_INBOX', 'AGENCY', 'OTHER'] as const;
export const MANUAL_CHANNELS = ['FACEBOOK', 'EMAIL_INBOX', 'AGENCY', 'OTHER'];
export const BOARD_CHANNELS = ['TOPCV', 'VIETNAMWORKS', 'ITVIEC', 'LINKEDIN'];
export type Classification = 'WITHIN_PLAN' | 'OVER_PLAN' | 'UNPLANNED';

// ------------------------------------------------------------------------------------------------ plans

/** `PlanService.LineView`. */
export interface PlanLine {
  id: UUID;
  orgUnitId: UUID;
  positionId?: UUID | null;
  proposedPositionRef?: string | null;
  jobTitleId?: UUID | null;
  gradeId?: UUID | null;
  actualHcAtStart?: number | null;
  actualFteAtStart?: number | null;
  plannedHc: number;
  plannedFte: number;
  plannedHires: number;
  plannedExits: number;
  budgetCostMonth?: number | null;
  budgetCostPeriod?: number | null;
  onCostRate?: number | null;
  costBasis?: string | null;
  coreSyncStatus?: string | null;
  remapStatus?: string | null;
  version: number;
}

/** `PlanService.PlanView`. */
export interface StaffingPlan {
  id: UUID;
  legalEntityId: UUID;
  planCode: string;
  name: string;
  periodStart: ISODate;
  periodEnd: ISODate;
  planVersion: number;
  previousVersionId?: UUID | null;
  changeReason?: string | null;
  currencyCode: string;
  status: string;
  submittedAt?: string | null;
  approvedAt?: string | null;
  costVisible: boolean;
  totalPlannedHc: number;
  totalPlannedFte: number;
  totalCostPeriod?: number | null;
  version: number;
  lines: PlanLine[];
  /** Non-blocking warnings (D-rec-dev1-04: `on-cost-rate-zero`). */
  warnings?: PlanWarning[];
}

/** `PlanService.PlanWarning`. */
export interface PlanWarning {
  code: string;
  message: string;
  /** The setting `rec.plan_on_cost_rate` of the legal entity is 0. */
  settingZero: boolean;
  /** Lines whose own on-cost rate is 0. */
  lineIds: UUID[];
}

export interface CreatePlanRequest {
  legalEntityId: UUID;
  planCode: string;
  name: string;
  periodStart: ISODate;
  periodEnd: ISODate;
}

export interface LineRequest {
  orgUnitId: UUID;
  positionId?: UUID | null;
  proposedPositionRef?: string | null;
  gradeId?: UUID | null;
  plannedHc: number;
  plannedFte?: number | null;
  plannedHires?: number | null;
  plannedExits?: number | null;
  budgetCostMonth?: number | null;
}

/** `PlanActualService.Figures`. */
export interface Figures {
  budgetHc: number;
  budgetFte: number;
  actualHc: number;
  actualFte: number;
  openVacancies: number;
  acceptedNotStarted: number;
  pendingApproval: number;
  variance: number;
  budgetCostPeriod?: number | null;
}

/** `PlanActualService.PlanActual` (R-01). */
export interface PlanActual {
  planId: UUID;
  planCode: string;
  planVersion: number;
  status: string;
  asOf: ISODate;
  actualsAvailable: boolean;
  costVisible: boolean;
  total: Figures;
  orgUnits: { orgUnitId: UUID; orgUnitCode?: string | null; orgUnitName?: string | null; figures: Figures }[];
  lines: {
    lineId: UUID;
    orgUnitId: UUID;
    orgUnitCode?: string | null;
    orgUnitName?: string | null;
    positionId?: UUID | null;
    proposedPositionRef?: string | null;
    remapStatus?: string | null;
    figures: Figures;
  }[];
}

// ------------------------------------------------------------------------------------------------ requisitions

export interface TeamMember {
  userAccountId: UUID;
  /** A {@link HIRING_TEAM_ROLES} code; rows saved before the catalogue may hold free text. */
  role: HiringTeamRole | string;
}

/** `RequisitionService.RequisitionView`. */
export interface Requisition {
  id: UUID;
  code: string;
  legalEntityId: UUID;
  orgUnitId: UUID;
  orgUnitName?: string | null;
  positionId?: UUID | null;
  jobTitleId?: UUID | null;
  jobTitleName?: string | null;
  gradeId?: UUID | null;
  staffingPlanLineId?: UUID | null;
  classification: Classification;
  vacancies: number;
  filledCount: number;
  reservedCount: number;
  openVacancies: number;
  reason: string;
  employmentType: string;
  workLocationId?: UUID | null;
  targetStartDate?: ISODate | null;
  salaryBasis?: string | null;
  compensationVisible: boolean;
  salaryMin?: number | null;
  salaryMax?: number | null;
  currencyCode: string;
  outOfBand: boolean;
  outOfBandJustification?: string | null;
  bandMin?: number | null;
  bandMax?: number | null;
  jdText?: string | null;
  hiringTeam: TeamMember[];
  status: string;
  submittedAt?: string | null;
  approvedAt?: string | null;
  closedAt?: string | null;
  closeReasonCode?: string | null;
  createdAt: string;
  version: number;
}

export interface RequisitionRequest {
  legalEntityId?: UUID;
  orgUnitId?: UUID;
  positionId?: UUID | null;
  gradeId?: UUID | null;
  vacancies?: number;
  reason?: string;
  targetStartDate?: ISODate | null;
  salaryMin?: number | null;
  salaryMax?: number | null;
  outOfBandJustification?: string | null;
  jdText?: string | null;
  hiringTeam?: TeamMember[];
}

/** `RequisitionService.PlanCheckView` (BR-REC-008). */
export interface PlanCheck {
  classification: Classification;
  staffingPlanId?: UUID | null;
  staffingPlanLineId?: UUID | null;
  plannedHc?: number | null;
  actualHc?: number | null;
  openOnLine?: number | null;
  acceptedOnLine?: number | null;
  available?: number | null;
}

// ------------------------------------------------------------------------------------------------ openings

export interface Finding {
  field: string;
  keyword: string;
  excerpt: string;
}

/** `OpeningService.PostingView`. */
export interface Posting {
  id: UUID;
  openingId: UUID;
  channel: string;
  channelDetail?: string | null;
  externalId?: string | null;
  url?: string | null;
  status: string;
  publishAt?: string | null;
  expireAt?: string | null;
  costAmount?: number | null;
  currencyCode: string;
  attempts: number;
  lastError?: string | null;
  /** Next automatic retry of a FAILED board posting (NFR-REC-007). */
  nextRetryAt?: string | null;
  updatedAt: string;
}

/** `OpeningService.OpeningView`. */
export interface Opening {
  id: UUID;
  requisitionId: UUID;
  requisitionCode: string;
  requisitionStatus: string;
  legalEntityId: UUID;
  orgUnitId: UUID;
  code: string;
  titleVi: string;
  titleEn?: string | null;
  jdVi?: string | null;
  jdEn?: string | null;
  requirements?: string | null;
  vacancies: number;
  salaryDisplay: string;
  visibility: string;
  workLocationId?: UUID | null;
  jobLevelCode?: string | null;
  status: string;
  openedAt?: string | null;
  closedAt?: string | null;
  version: number;
  contentWarnings: Finding[];
  postings: Posting[];
  hiringTeam?: TeamMember[];
}

export interface OpeningRequest {
  requisitionId?: UUID;
  titleVi?: string;
  titleEn?: string | null;
  jdVi?: string | null;
  requirements?: string | null;
  vacancies?: number;
  salaryDisplay?: string;
  visibility?: string;
  hiringTeam?: TeamMember[];
}

export interface PostingRequest {
  channel: string;
  channelDetail?: string | null;
  url?: string | null;
  expireAt?: string | null;
  costAmount?: number | null;
}

// ------------------------------------------------------------------------------------------------ reports

/** `RequisitionAgeingReport.Row`. */
export interface AgeingRow {
  id: UUID;
  code: string;
  orgUnitId: UUID;
  orgUnitName?: string | null;
  classification: Classification;
  status: string;
  vacancies: number;
  openVacancies: number;
  createdAt: string;
  submittedAt?: string | null;
  approvedAt?: string | null;
  daysOpen: number;
  approvalCycleDays?: number | null;
  ageingBucket: string;
}

/** `RequisitionAgeingReport.Report` (R-02). */
export interface AgeingReport {
  rows: AgeingRow[];
  byStatus: Record<string, number>;
  byAgeing: Record<string, number>;
  averageApprovalCycleDays?: number | null;
  openVacancies: number;
}

// ------------------------------------------------------------------------------------------------ calls

export const plansApi = {
  list: (params?: { legalEntityId?: UUID; status?: string }) => http.get<StaffingPlan[]>(`${BASE}/staffing-plans`, { params }),
  get: (id: UUID) => http.get<StaffingPlan>(`${BASE}/staffing-plans/${id}`),
  create: (body: CreatePlanRequest) => http.post<StaffingPlan>(`${BASE}/staffing-plans`, body),
  remove: (id: UUID) => http.delete(`${BASE}/staffing-plans/${id}`),
  revise: (id: UUID, reason: string) => http.post<StaffingPlan>(`${BASE}/staffing-plans/${id}/revise`, { changeReason: reason }),
  prefill: (id: UUID) => http.post<{ actualsAvailable: boolean; linesCreated: number; linesUpdated: number }>(`${BASE}/staffing-plans/${id}/prefill`),
  addLine: (id: UUID, body: LineRequest) => http.post<PlanLine>(`${BASE}/staffing-plans/${id}/lines`, body),
  deleteLine: (id: UUID, lineId: UUID) => http.delete(`${BASE}/staffing-plans/${id}/lines/${lineId}`),
  confirmRemap: (id: UUID, lineId: UUID) => http.post<PlanLine>(`${BASE}/staffing-plans/${id}/lines/${lineId}/confirm-remap`),
  submit: (id: UUID) => http.post<StaffingPlan>(`${BASE}/staffing-plans/${id}/submit`),
  actuals: (id: UUID) => http.get<PlanActual>(`${BASE}/staffing-plans/${id}/actuals`),
};

export const requisitionsApi = {
  list: (params?: { status?: string; orgUnitId?: UUID; legalEntityId?: UUID }) => http.get<Requisition[]>(`${BASE}/requisitions`, { params }),
  get: (id: UUID) => http.get<Requisition>(`${BASE}/requisitions/${id}`),
  create: (body: RequisitionRequest) => http.post<Requisition>(`${BASE}/requisitions`, body),
  update: (id: UUID, body: RequisitionRequest) => http.put<Requisition>(`${BASE}/requisitions/${id}`, body),
  planCheck: (id: UUID) => http.get<PlanCheck>(`${BASE}/requisitions/${id}/plan-check`),
  submit: (id: UUID) => http.post<Requisition>(`${BASE}/requisitions/${id}/submit`),
  hold: (id: UUID, reason?: string) => http.post<Requisition>(`${BASE}/requisitions/${id}/hold`, { reason }),
  resume: (id: UUID) => http.post<Requisition>(`${BASE}/requisitions/${id}/resume`),
  close: (id: UUID, reasonCode: string) => http.post<Requisition>(`${BASE}/requisitions/${id}/close`, { reasonCode }),
  cancel: (id: UUID, reasonCode: string) => http.post<Requisition>(`${BASE}/requisitions/${id}/cancel`, { reasonCode }),
};

export const openingsApi = {
  list: (params?: { status?: string; requisitionId?: UUID }) => http.get<Opening[]>(`${BASE}/openings`, { params }),
  get: (id: UUID) => http.get<Opening>(`${BASE}/openings/${id}`),
  create: (body: OpeningRequest) => http.post<Opening>(`${BASE}/openings`, body),
  update: (id: UUID, body: OpeningRequest) => http.put<Opening>(`${BASE}/openings/${id}`, body),
  open: (id: UUID) => http.post<Opening>(`${BASE}/openings/${id}/open`),
  hold: (id: UUID) => http.post<Opening>(`${BASE}/openings/${id}/hold`),
  close: (id: UUID, status: string, reason?: string) => http.post<Opening>(`${BASE}/openings/${id}/close`, { status, reason }),
  addPosting: (id: UUID, body: PostingRequest) => http.post<Posting>(`${BASE}/openings/${id}/postings`, body),
  publish: (postingId: UUID, body: { acknowledgeWarnings?: boolean; url?: string | null }) =>
    http.post<Posting>(`${BASE}/postings/${postingId}/publish`, body),
  unpublish: (postingId: UUID) => http.post<Posting>(`${BASE}/postings/${postingId}/unpublish`),
  importApplications: (postingId: UUID) =>
    http.post<{ received: number; imported: number; duplicates: number }>(`${BASE}/postings/${postingId}/import-applications`),
};

export const reportsApi = {
  ageing: (params?: { legalEntityId?: UUID; orgUnitId?: UUID; status?: string; includeClosed?: boolean }) =>
    http.get<AgeingReport>(`${BASE}/reports/requisition-ageing`, { params }),
  planVsActual: (params: { planId?: UUID; legalEntityId?: UUID; date?: ISODate }) =>
    http.get<PlanActual>(`${BASE}/reports/plan-vs-actual`, { params }),
};

// ------------------------------------------------------------------------------------------------ lookups

/** Core lookups restated here (modules may not import each other). */
export interface LegalEntityLookup {
  id: UUID;
  code: string;
  current?: { legalNameVi?: string | null; shortName?: string | null } | null;
}

export interface OrgUnitLookup {
  id: UUID;
  code: string;
  nameVi?: string | null;
  nameEn?: string | null;
  legalEntityId?: UUID | null;
}

export const lookupApi = {
  legalEntities: () => http.get<LegalEntityLookup[]>('/core/legal-entities'),
  orgUnits: () => http.get<OrgUnitLookup[]>('/core/org-units', { params: { includeClosed: false } }),
};
