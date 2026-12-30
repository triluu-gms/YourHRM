import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

// ------------------------------------------------------------------------------------------------ codes

/** `att.overtime_request.status` (overtime_request_status_ck). */
export type OvertimeStatus = 'DRAFT' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';
export const OVERTIME_STATUSES: OvertimeStatus[] = ['DRAFT', 'PENDING', 'APPROVED', 'REJECTED', 'CANCELLED'];

/** `OvertimeService.CONSENT_METHODS`: ESS (the employee's own action), PAPER (signed form), MANAGER_RECORDED. */
export const CONSENT_METHODS = ['ESS', 'PAPER', 'MANAGER_RECORDED'] as const;
export type ConsentMethod = (typeof CONSENT_METHODS)[number] | 'AUTO_DETECTED';

/** `att.overtime_request.source`: planned before (PRE_APPROVAL) or detected from punches (DETECTED, BR-ATT-043). */
export type OvertimeSource = 'PRE_APPROVAL' | 'DETECTED';
/** `att.overtime_request.comp_choice`: overtime pay or time off in lieu (BR-ATT-050). */
export const COMP_CHOICES = ['PAY', 'TOIL'] as const;
export type CompChoice = (typeof COMP_CHOICES)[number];

/** `att.overtime_result.ot_category` (overtime_result_category_ck): each minute falls into exactly one. */
export const OT_CATEGORIES = ['OT-WD', 'OT-RD', 'OT-PH', 'OT-WD-N', 'OT-RD-N', 'OT-PH-N'] as const;
export type OtCategory = (typeof OT_CATEGORIES)[number];

/** `OvertimeRules.Level`. */
export type CapLevel = 'OK' | 'WARN' | 'EXCEEDED';
/** `att.ot_cap_ledger.regime_code`. */
export type OtRegime = 'STANDARD_200' | 'EXTENDED_300';

// ------------------------------------------------------------------------------------------------ records

/** `OvertimeService.Finding`: BLOCK keeps the request in DRAFT, WARN is shown to the requester. */
export interface Finding {
  code: string;
  severity: 'BLOCK' | 'WARN';
  message: string;
  data?: Record<string, unknown> | null;
}

// Dev3 ta-p2-r2 (D-ta-dev3-05)
/** `OvertimeService.CapWarnings`: what the caps would say about a DRAFT if confirmed now (read-only, never blocks). */
export interface OvertimeCapWarnings {
  requestId: UUID;
  workDate: ISODate;
  plannedMinutes: number;
  /** A finding will stop the confirmation unless an authorised override is given. */
  wouldBlock: boolean;
  findings: Finding[];
}
// end Dev3 ta-p2-r2

/** `OvertimeService.CategoryMinutes`. */
export interface CategoryMinutes {
  category: OtCategory;
  minutes: number;
  precededByDayOt: boolean;
}

/** `OvertimeService.RequestView`. */
export interface OvertimeRequestView {
  id: UUID;
  employmentId: UUID;
  legalEntityId: UUID;
  requestGroupId?: UUID | null;
  workDate: ISODate;
  plannedStartAt: ISOInstant;
  plannedEndAt: ISOInstant;
  plannedMinutes: number;
  reason?: string | null;
  status: OvertimeStatus;
  employeeConsent: boolean;
  consentMethod?: ConsentMethod | null;
  consentAt?: ISOInstant | null;
  protectedWorker: boolean;
  capOverride: boolean;
  capOverrideReason?: string | null;
  workflowInstanceId?: UUID | null;
  decidedAt?: ISOInstant | null;
  categories: CategoryMinutes[];
  version: number;
  /** Dev3 ta-p2 (BR-ATT-043 / 050). */
  source?: OvertimeSource | null;
  compChoice?: CompChoice | null;
}

/** `OvertimeStore.DetectionRow`: what overtime detection found on a day (BR-ATT-043). */
export interface OvertimeDetectionView {
  id: UUID;
  employmentId: UUID;
  workDate: ISODate;
  policySetId: UUID;
  mode: 'CONFIRM' | 'AUTO';
  uncoveredMin: number;
  countedMin: number;
  autoApprovedMin: number;
  pendingConfirmMin: number;
}

/** `OvertimeService.Outcome`. */
export interface OvertimeOutcome {
  request: OvertimeRequestView;
  submitted: boolean;
  findings: Finding[];
}

/** `OvertimeStore.ResultView`: paid overtime per work date and category. */
export interface OvertimeResultView {
  id: UUID;
  employmentId: UUID;
  workDate: ISODate;
  otCategory: OtCategory;
  actualMinutes: number;
  approvedMinutes: number;
  paidMinutes: number;
  precededByDayOt: boolean;
  calcVersion: number;
  legalPackId?: UUID | null;
}

/** `OvertimeService.CapView`: MONTH / YEAR per legal entity, PERSON_YEAR across the person's legal entities (BR-ATT-047). */
export interface OvertimeCapView {
  kind: 'MONTH' | 'YEAR' | 'PERSON_YEAR';
  periodStart: ISODate;
  regime: OtRegime | string;
  capMin: number;
  openingMin: number;
  approvedMin: number;
  pendingMin: number;
  paidMin: number;
  overrideMin: number;
  usedMin: number;
  level: CapLevel;
}

/** `OvertimeService.RegimeView` (BR-ATT-049). */
export interface OvertimeRegimeView {
  legalEntityId: UUID;
  asOf: ISODate;
  regimeRequested: OtRegime | string;
  regimeApplied: OtRegime | string;
  noticeRef?: string | null;
  noticeRequired: boolean;
  monthCapMin: number;
  yearCapMin: number;
}

/** `OvertimeController.CreateRequest`; times are local `HH:mm`. */
export interface CreateOvertimeRequest {
  employmentIds: UUID[];
  workDate: ISODate;
  startTime: string;
  endTime: string;
  reason?: string | null;
  consent?: boolean;
  consentMethod?: ConsentMethod | null;
  submit?: boolean;
  capOverrideReason?: string | null;
}

export interface RangeParams {
  from: ISODate;
  to: ISODate;
}

// ------------------------------------------------------------------------------------------------ client

const BASE = '/attendance';

export const overtimeApi = {
  create: (body: CreateOvertimeRequest) => http.post<OvertimeOutcome[]>(`${BASE}/overtime-requests`, body),
  get: (id: UUID) => http.get<OvertimeRequestView>(`${BASE}/overtime-requests/${id}`),
  /** Without a method the server records ESS for the employee's own request, MANAGER_RECORDED otherwise (FE-BUG-014). */
  consent: (id: UUID, consentMethod?: ConsentMethod | null) =>
    http.post<OvertimeRequestView>(`${BASE}/overtime-requests/${id}/consent`, { consentMethod: consentMethod ?? null }),
  submit: (id: UUID, capOverrideReason?: string | null) =>
    http.post<OvertimeOutcome>(`${BASE}/overtime-requests/${id}/submit`, { capOverrideReason: capOverrideReason || null }),
  cancel: (id: UUID, reason?: string | null) =>
    http.post<OvertimeRequestView>(`${BASE}/overtime-requests/${id}/cancel`, { reason: reason || null }),
  list: (employmentId: UUID, p: RangeParams) =>
    http.get<OvertimeRequestView[]>(`${BASE}/employments/${employmentId}/overtime-requests`, { params: { ...p } }),
  results: (employmentId: UUID, p: RangeParams) =>
    http.get<OvertimeResultView[]>(`${BASE}/employments/${employmentId}/overtime-results`, { params: { ...p } }),
  caps: (employmentId: UUID, date: ISODate) =>
    http.get<OvertimeCapView[]>(`${BASE}/employments/${employmentId}/overtime-caps`, { params: { date } }),
  /** Dev3 ta-p2: PAY or TOIL before the approval (BR-ATT-050); the ESS variant acts on the caller's own request. */
  chooseComp: (id: UUID, compChoice: CompChoice, self = false) =>
    http.put<OvertimeRequestView>(`${BASE}${self ? '/me' : ''}/overtime-requests/${id}/comp-choice`, { compChoice }),
  detections: (employmentId: UUID, p: RangeParams) =>
    http.get<OvertimeDetectionView[]>(`${BASE}/employments/${employmentId}/overtime-detections`, { params: { ...p } }),
  // Dev3 ta-p2-r2 (D-ta-dev3-05): cap warnings of detected drafts / of one draft; `self` = the ESS endpoint
  capWarnings: (employmentId: UUID | undefined, p: RangeParams, self = false) =>
    self
      ? http.get<OvertimeCapWarnings[]>(`${BASE}/me/overtime-requests/cap-warnings`, { params: { ...p, employmentId } })
      : http.get<OvertimeCapWarnings[]>(`${BASE}/employments/${employmentId}/overtime-requests/cap-warnings`, { params: { ...p } }),
  requestCapWarnings: (id: UUID) => http.get<OvertimeCapWarnings>(`${BASE}/overtime-requests/${id}/cap-warnings`),
  // end Dev3 ta-p2-r2
  regime: (legalEntityId: UUID, date: ISODate) =>
    http.get<OvertimeRegimeView>(`${BASE}/legal-entities/${legalEntityId}/overtime-regime`, { params: { date } }),
};
