import { http, type ISODate, type UUID } from '@/shared/api';

/**
 * Rosters (BR-ATT-017/018, backend `web.roster.RosterController`), shift swaps between colleagues (BR-ATT-019,
 * `web.roster.ShiftSwapController`) and day swaps with a make-up day (BR-ATT-004, `web.schedule.DaySwapController`).
 */

const BASE = '/attendance';

export type DayKind = 'WORK' | 'REST' | 'OFF';
export type RosterStatus = 'DRAFT' | 'PUBLISHED' | 'CANCELLED';

/** `RosterService.RosterSummary`. */
export interface RosterSummary {
  id: UUID;
  legalEntityId: UUID;
  orgUnitId: UUID;
  locationId?: UUID | null;
  periodStart: ISODate;
  periodEnd: ISODate;
  name: string;
  status: RosterStatus;
  copiedFromId?: UUID | null;
  validatedAt?: string | null;
  findingCount?: number | null;
  blockingCount?: number | null;
  overrideReason?: string | null;
  cancelReason?: string | null;
  publishedAt?: string | null;
  version: number;
}

/** `RosterService.LineView`. */
export interface RosterLine {
  id: UUID;
  employmentId: UUID;
  employeeLabel?: string | null;
  workDate: ISODate;
  dayKind: DayKind;
  shiftId?: UUID | null;
  shiftCode?: string | null;
  lineVersion: number;
  note?: string | null;
}

export interface RosterView {
  roster: RosterSummary;
  lines: RosterLine[];
}

/** `RosterService.FindingView`; on a refused publication the problem's `findings` carry the same fields. */
export interface RosterFinding {
  employmentId?: UUID | null;
  employeeLabel?: string | null;
  workDate?: ISODate | null;
  code: string;
  severity: 'BLOCKING' | 'WARNING';
  message: string;
}

export interface RosterValidation {
  rosterId: UUID;
  findingCount: number;
  blockingCount: number;
  findings: RosterFinding[];
}

export interface CopyResult {
  roster: RosterView;
  copiedLines: number;
  skippedLines: number;
}

export interface RosterCreateRequest {
  legalEntityId: UUID;
  orgUnitId: UUID;
  locationId?: UUID | null;
  periodStart: ISODate;
  periodEnd: ISODate;
  name: string;
}

export interface LineInput {
  employmentId: UUID;
  workDate: ISODate;
  dayKind: DayKind;
  shiftId?: UUID | null;
  shiftCode?: string | null;
  note?: string | null;
}

export interface LinesRequest {
  version: number;
  lines?: LineInput[];
  remove?: { employmentId: UUID; workDate: ISODate }[];
  overrideReason?: string | null;
}

export interface RosterListParams {
  legalEntityId?: UUID;
  orgUnitId?: UUID;
  status?: RosterStatus;
  from: ISODate;
  to: ISODate;
}

export const rosterApi = {
  list: (p: RosterListParams) => http.get<RosterSummary[]>(`${BASE}/rosters`, { params: { ...p } }),
  get: (id: UUID) => http.get<RosterView>(`${BASE}/rosters/${id}`),
  create: (body: RosterCreateRequest) => http.post<RosterView>(`${BASE}/rosters`, body),
  copy: (id: UUID, body: { periodStart: ISODate; name?: string }) => http.post<CopyResult>(`${BASE}/rosters/${id}/copy`, body),
  fill: (id: UUID, body: { version: number; employmentIds?: UUID[] }) => http.post<RosterView>(`${BASE}/rosters/${id}/fill`, body),
  putLines: (id: UUID, body: LinesRequest) => http.put<RosterView>(`${BASE}/rosters/${id}/lines`, body),
  validate: (id: UUID) => http.post<RosterValidation>(`${BASE}/rosters/${id}/validate`, {}),
  publish: (id: UUID, body: { version: number; overrideReason?: string | null }) =>
    http.post<RosterView>(`${BASE}/rosters/${id}/publish`, body),
  cancel: (id: UUID, body: { version: number; reason: string }) => http.post<RosterView>(`${BASE}/rosters/${id}/cancel`, body),
};

// ------------------------------------------------------------------------------------------------ shift swaps

export type ShiftSwapStatus = 'PENDING_PARTNER' | 'PENDING_APPROVAL' | 'APPROVED' | 'DECLINED' | 'REJECTED' | 'CANCELLED' | 'FAILED';

/** `ShiftSwapService.SwapView`. */
export interface ShiftSwap {
  id: UUID;
  rosterId: UUID;
  requesterEmploymentId: UUID;
  requesterLabel?: string | null;
  requesterDate: ISODate;
  partnerEmploymentId: UUID;
  partnerLabel?: string | null;
  partnerDate: ISODate;
  reasonText: string;
  status: ShiftSwapStatus;
  partnerNote?: string | null;
  failureReason?: string | null;
  createdAt: string;
  version: number;
  /** REQUESTER / PARTNER for the caller's own requests, null in the shift lead's list. */
  myRole?: 'REQUESTER' | 'PARTNER' | null;
}

/**
 * `ShiftSwapService.Candidate`: a colleague of the same published roster and their day. Display name only, no employee
 * code or contact (D-ta-dev1-09 b, data minimisation).
 */
export interface SwapCandidate {
  employmentId: UUID;
  displayName?: string | null;
  workDate: ISODate;
  dayKind: DayKind;
  shiftCode?: string | null;
}

export interface ShiftSwapRequest {
  requesterDate: ISODate;
  partnerEmploymentId: UUID;
  partnerDate: ISODate;
  reason: string;
}

export const shiftSwapApi = {
  list: (p: { orgUnitId?: UUID; status?: ShiftSwapStatus; from: ISODate; to: ISODate }) =>
    http.get<ShiftSwap[]>(`${BASE}/shift-swaps`, { params: { ...p } }),
  mine: () => http.get<ShiftSwap[]>(`${BASE}/me/shift-swaps`),
  candidates: (date: ISODate) => http.get<SwapCandidate[]>(`${BASE}/me/shift-swaps/candidates`, { params: { date } }),
  request: (body: ShiftSwapRequest) => http.post<ShiftSwap>(`${BASE}/me/shift-swaps`, body),
  accept: (id: UUID, note?: string) => http.post<ShiftSwap>(`${BASE}/me/shift-swaps/${id}/accept`, { note }),
  decline: (id: UUID, note?: string) => http.post<ShiftSwap>(`${BASE}/me/shift-swaps/${id}/decline`, { note }),
  cancel: (id: UUID) => http.post<ShiftSwap>(`${BASE}/me/shift-swaps/${id}/cancel`, {}),
};

// ------------------------------------------------------------------------------------------------ day swaps

/** `DaySwapService.SwapView`. */
export interface DaySwap {
  id: UUID;
  legalEntityId: UUID;
  locationId?: UUID | null;
  employeeCategoryCode?: string | null;
  offDate: ISODate;
  workDate: ISODate;
  nameVi: string;
  nameEn?: string | null;
  reasonText: string;
  legalRef?: string | null;
  status: 'ACTIVE' | 'CANCELLED';
  cancelReason?: string | null;
  version: number;
}

export interface DaySwapRequest {
  legalEntityId: UUID;
  locationId?: UUID | null;
  employeeCategoryCode?: string | null;
  offDate: ISODate;
  workDate: ISODate;
  nameVi: string;
  nameEn?: string | null;
  reasonText: string;
  legalRef?: string | null;
}

export const daySwapApi = {
  list: (p: { legalEntityId: UUID; from: ISODate; to: ISODate; includeCancelled?: boolean }) =>
    http.get<DaySwap[]>(`${BASE}/day-swaps`, { params: { ...p } }),
  create: (body: DaySwapRequest) => http.post<DaySwap>(`${BASE}/day-swaps`, body),
  cancel: (id: UUID, body: { reason: string; version: number }) => http.post<DaySwap>(`${BASE}/day-swaps/${id}/cancel`, body),
};
