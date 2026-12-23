import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/*
 * Dev1 ppl-p2 (BR-PPL-005/006/033/034/036/038/039/042/121/122): API of the "organisation & assignment" area.
 * Shapes mirror the backend records named on each type.
 */

// ------------------------------------------------------------------------------------------ mass change (036/039)

export type BatchStatus =
  | 'DRAFT'
  | 'PENDING_APPROVAL'
  | 'APPROVED'
  | 'RUNNING'
  | 'COMPLETED'
  | 'COMPLETED_WITH_ERRORS'
  | 'REJECTED'
  | 'CANCELLED';
export type ItemStatus = 'PENDING' | 'APPLIED' | 'FAILED' | 'SKIPPED';
/** `MassChangeService.TEMPLATE_KEYS`. */
export const TEMPLATE_KEYS = ['orgUnitId', 'positionId', 'jobTitleId', 'gradeId', 'managerEmploymentId', 'locationId', 'costCentreId'] as const;
export type TemplateKey = (typeof TEMPLATE_KEYS)[number];

/** `MassChangeService.BatchView`. */
export interface BatchView {
  id: UUID;
  kind: 'MASS_CHANGE' | 'REORG';
  title: string;
  legalEntityId?: UUID | null;
  reasonCode: string;
  effectiveDate: ISODate;
  template: Partial<Record<TemplateKey, string>>;
  signatoryName?: string | null;
  signatoryTitle?: string | null;
  comment?: string | null;
  status: BatchStatus;
  workflowInstanceId?: UUID | null;
  reorgPackageId?: UUID | null;
  reorgPackageCode?: string | null;
  total: number;
  pending: number;
  applied: number;
  failed: number;
  skipped: number;
  runCount: number;
  startedAt?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  createdAt?: ISOInstant | null;
}

/** `MassChangeService.ItemView`. */
export interface ItemView {
  id: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  target: Record<string, string>;
  status: ItemStatus;
  errorCode?: string | null;
  errorMessage?: string | null;
  assignmentId?: UUID | null;
  decisionId?: UUID | null;
  decisionNo?: string | null;
  attempts: number;
  processedAt?: ISOInstant | null;
}

/** `MassChangeController.CreateBody`. */
export interface CreateBatch {
  title: string;
  reasonCode: string;
  effectiveDate: ISODate;
  template: Partial<Record<TemplateKey, UUID>>;
  employmentIds?: UUID[];
  orgUnitIds?: UUID[];
  signatoryName?: string | null;
  signatoryTitle?: string | null;
  comment?: string | null;
}

/** A batch still moving: the page polls it. */
export const isActive = (s: BatchStatus) => s === 'APPROVED' || s === 'RUNNING';

// ------------------------------------------------------------------------------------------ timeline (006)

export const TIMELINE_CATEGORIES = [
  'HIRE',
  'ASSIGNMENT',
  'SALARY',
  'CONTRACT',
  'SUSPENSION',
  'DISCIPLINE',
  'REWARD',
  'APPRAISAL',
  'TRAINING',
  'SEPARATION',
  'PERSONAL',
] as const;
export type TimelineCategory = (typeof TIMELINE_CATEGORIES)[number];

/** `TimelineService.Entry`. */
export interface TimelineEntry {
  id: UUID;
  category: TimelineCategory;
  eventType: string;
  effectiveDate?: ISODate | null;
  recordedAt?: ISOInstant | null;
  actorUserId?: UUID | null;
  employmentId?: UUID | null;
  legalEntityId?: UUID | null;
  sourceDocumentKind?: 'DECISION' | 'APPENDIX' | 'CONTRACT' | 'DOCUMENT' | null;
  sourceDocumentId?: UUID | null;
  retro: boolean;
  summary: Record<string, unknown>;
}

// ------------------------------------------------------------------------------------------ rehire (005)

export type SeniorityMode = 'NEW' | 'RECOGNISE_PRIOR' | 'CUSTOM';

/** `RehireService.HistoryEntry`. */
export interface HistoryEntry {
  employmentId: UUID;
  employeeNo: string;
  legalEntityId: UUID;
  hireType: string;
  hireDate: ISODate;
  endDate?: ISODate | null;
  originalHireDate?: ISODate | null;
  seniorityDate?: ISODate | null;
  status: string;
  rehireEligible?: boolean | null;
  previousEmploymentId?: UUID | null;
  separation?: {
    separationType?: string | null;
    reasonCode?: string | null;
    lastWorkingDate?: ISODate | null;
    terminationDate?: ISODate | null;
    rehireEligible?: boolean | null;
    status: string;
  } | null;
}

export interface History {
  personId: UUID;
  rehireEligible: boolean;
  employments: HistoryEntry[];
}

/** `RehireService.SeniorityView`. */
export interface SeniorityView {
  employmentId: UUID;
  hireDate: ISODate;
  originalHireDate?: ISODate | null;
  seniorityDate?: ISODate | null;
  mode?: SeniorityMode | null;
  recognisedDays: number;
  previousEmploymentIds: UUID[];
}

export interface SeniorityChoice {
  mode: SeniorityMode;
  seniorityDate?: ISODate | null;
  previousEmploymentIds?: UUID[];
  reason: string;
}

// ------------------------------------------------------------------------------------------ grade step (042)

/** `GradeProgressionService.Rule`. */
export interface GradeRule {
  id: UUID;
  gradeId: UUID;
  intervalMonths: number;
  nextGradeId?: UUID | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
}

/** `GradeProgressionService.Eligibility`. */
export interface Eligibility {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  legalEntityId: UUID;
  gradeId?: UUID | null;
  gradeStart?: ISODate | null;
  intervalMonths?: number | null;
  extensionMonths: number;
  eligibleOn?: ISODate | null;
  nextGradeId?: UUID | null;
  due: boolean;
}

// ------------------------------------------------------------------------------------------ MSS (121/122)

/** `MssService.Member`. */
export interface TeamMember {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  orgUnitId?: UUID | null;
  positionId?: UUID | null;
  jobTitleId?: UUID | null;
  managerEmploymentId?: UUID | null;
  direct: boolean;
  status: string;
  hireDate: ISODate;
}

export interface Team {
  managerEmploymentIds: UUID[];
  asOf: ISODate;
  members: TeamMember[];
}

/** `MssController.ChangeBody`. */
export interface ManagerChange {
  reasonCode: string;
  effectiveDate: ISODate;
  orgUnitId?: UUID | null;
  jobTitleId?: UUID | null;
  gradeId?: UUID | null;
  managerEmploymentId?: UUID | null;
  locationId?: UUID | null;
  comment?: string | null;
}

/** `AssignmentService.ChangeResult` (the fields the MSS page shows). */
export interface ChangeResult {
  requestId?: UUID | null;
  status: string;
  decisionNo?: string | null;
}

/** `ApprovalDelegations.Delegation`. */
export interface Delegation {
  id: UUID;
  delegatorUserId: UUID;
  delegateUserId: UUID;
  processTypeCodes: string[];
  includePending: boolean;
  validFrom: ISODate;
  /** exclusive */
  validTo: ISODate;
  reason: string;
  status: 'ACTIVE' | 'SCHEDULED' | 'EXPIRED' | 'REVOKED';
}

export interface DelegationCreate {
  delegateUserId: UUID;
  processTypeCodes?: string[];
  includePending?: boolean;
  validFrom: ISODate;
  validTo: ISODate;
  reason: string;
}

// ------------------------------------------------------------------------------------------ assignment lines (033/034)

/** `AssignmentService.LineView`. */
export interface LineView {
  assignmentKey: UUID;
  assignmentType: 'CONCURRENT' | 'SECONDMENT';
  homeLegalEntityId?: UUID | null;
  hostLegalEntityId?: UUID | null;
  payingLegalEntityId?: UUID | null;
  costRecharge: boolean;
  allowanceComponentCode?: string | null;
  allowanceAmount?: number | null;
  allowanceCurrencyCode?: string | null;
  allowanceVisible: boolean;
  /** The line's versions, newest last (`AssignmentService.AssignmentView`). */
  versions: {
    id: UUID;
    orgUnitId?: UUID | null;
    positionId?: UUID | null;
    managerEmploymentId?: UUID | null;
    fte?: number | null;
    validFrom: ISODate;
    validTo?: ISODate | null;
    decisionNo?: string | null;
  }[];
}

// ------------------------------------------------------------------------------------------ calls

const MC = '/people/mass-changes';
const GP = '/people/grade-progression';
const MSS = '/people/mss';

export const orgApi = {
  // mass change
  batches: (status?: BatchStatus) => http.get<BatchView[]>(MC, { params: { status } }),
  batch: (id: UUID) => http.get<BatchView>(`${MC}/${id}`),
  items: (id: UUID, status?: ItemStatus, offset = 0, limit = 100) =>
    http.get<ItemView[]>(`${MC}/${id}/items`, { params: { status, offset, limit } }),
  createBatch: (body: CreateBatch) => http.post<BatchView>(MC, body),
  submit: (id: UUID) => http.post<BatchView>(`${MC}/${id}/submit`, {}),
  cancel: (id: UUID) => http.post<BatchView>(`${MC}/${id}/cancel`, {}),
  rerun: (id: UUID) => http.post<BatchView>(`${MC}/${id}/rerun`, {}),
  fixItem: (id: UUID, itemId: UUID, target: Partial<Record<TemplateKey, UUID>>) =>
    http.put<ItemView>(`${MC}/${id}/items/${itemId}/target`, target),
  skipItem: (id: UUID, itemId: UUID) => http.post<ItemView>(`${MC}/${id}/items/${itemId}/skip`, {}),

  // timeline
  timeline: (employmentId: UUID, category?: TimelineCategory[]) =>
    http.get<TimelineEntry[]>(`/people/employments/${employmentId}/timeline`, {
      params: { category: category && category.length ? category.join(',') : undefined },
    }),

  // rehire
  history: (personId: UUID) => http.get<History>(`/people/persons/${personId}/employment-history`),
  seniority: (employmentId: UUID) => http.get<SeniorityView>(`/people/employments/${employmentId}/seniority`),
  chooseSeniority: (employmentId: UUID, body: SeniorityChoice) =>
    http.put<SeniorityView>(`/people/employments/${employmentId}/seniority`, body),

  // grade step
  rules: () => http.get<GradeRule[]>(`${GP}/rules`),
  createRule: (body: Omit<GradeRule, 'id' | 'validTo'>) => http.post<GradeRule>(`${GP}/rules`, body),
  due: (withinDays: number) => http.get<Eligibility[]>(`${GP}/due`, { params: { withinDays } }),
  propose: (withinDays: number, title?: string) => http.post<BatchView[]>(`${GP}/proposals`, { withinDays, title }),

  // MSS
  team: (all: boolean) => http.get<Team>(`${MSS}/team`, { params: { all } }),
  initiate: (employmentId: UUID, body: ManagerChange) => http.post<ChangeResult>(`${MSS}/team/${employmentId}/changes`, body),
  managerReasons: () => http.get<string[]>(`${MSS}/change-reasons`),
  delegations: () => http.get<{ available: boolean; items: Delegation[] }>(`${MSS}/delegations`),
  delegate: (body: DelegationCreate) => http.post<Delegation>(`${MSS}/delegations`, body),
  revokeDelegation: (id: UUID) => http.post<void>(`${MSS}/delegations/${id}/revoke`, {}),

  // assignment lines
  lines: (employmentId: UUID) => http.get<LineView[]>(`/people/employments/${employmentId}/assignment-lines`),
  endLine: (employmentId: UUID, key: UUID, lastDay: ISODate, reason: string) =>
    http.post<unknown>(`/people/employments/${employmentId}/assignment-lines/${key}/end`, { lastDay, reason }),
};
