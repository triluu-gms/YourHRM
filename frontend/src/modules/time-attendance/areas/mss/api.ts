import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

const BASE = '/attendance';

// ------------------------------------------------------------------------------------------- MSS dashboard

/** `MssDashboardService.DayStatus` (BR-ATT-081). */
export const DAY_STATUSES = ['PRESENT', 'LATE', 'ABSENT', 'NOT_YET', 'ON_LEAVE', 'ON_TRIP', 'WFH', 'OFF'] as const;
export type DayStatus = (typeof DAY_STATUSES)[number];
export const PENDING_KINDS = ['LEAVE', 'OVERTIME', 'CORRECTION', 'TRIP', 'WFH'] as const;
export type PendingKind = (typeof PENDING_KINDS)[number];

export interface MemberStatus {
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  orgUnitId: UUID;
  status: DayStatus;
  firstIn?: string | null;
  shiftStart?: string | null;
  absenceKind?: string | null;
  leaveTypeCode?: string | null;
  otMonthMin?: number | null;
  otMonthCapMin?: number | null;
  otYearMin?: number | null;
  otYearCapMin?: number | null;
  otLevel?: 'OK' | 'WARN' | 'EXCEEDED' | null;
  // Dev4 ta-p2-r3 (D-ta-r2-dev4-08): late return after the gap of a SPLIT shift (lateReturnAt null = not back yet)
  lateReturnBlockStart?: string | null;
  lateReturnAt?: string | null;
}

export interface PendingView {
  kind: PendingKind;
  id: UUID;
  employmentId: UUID;
  date: ISODate;
  workflowInstanceId?: UUID | null;
}

export interface Dashboard {
  date: ISODate;
  counts: Record<DayStatus, number>;
  members: MemberStatus[];
  pendingCounts: Record<PendingKind, number>;
  pending: PendingView[];
  otWarnings: number;
  otExceeded: number;
}

// ------------------------------------------------------------------------------------------- team calendar

export interface TeamMember {
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  orgUnitId: UUID;
}

/** kind LEAVE / TRIP / WFH, or AWAY for a colleague in ESS; typeCode null when not visible. */
export interface TeamAbsence {
  employmentId: UUID;
  kind: 'LEAVE' | 'TRIP' | 'WFH' | 'AWAY';
  typeCode?: string | null;
  status: 'PENDING' | 'APPROVED';
  startDate: ISODate;
  endDate: ISODate;
  startPart: string;
  endPart: string;
  unit: 'DAY' | 'HOUR';
}

export interface DayStaffing {
  date: ISODate;
  orgUnitId: UUID;
  scheduled: number;
  awayApproved: number;
  awayPending: number;
  available: number;
  minAvailable?: number | null;
  underMinimum: boolean;
  underMinimumIfPendingApproved: boolean;
}

export interface TeamCalendar {
  from: ISODate;
  to: ISODate;
  members: TeamMember[];
  absences: TeamAbsence[];
  staffing: DayStaffing[];
}

export interface MinStaffing {
  id: UUID;
  legalEntityId: UUID;
  orgUnitId: UUID;
  minAvailable: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
}

// ------------------------------------------------------------------------------------------- trips / WFH

export type TripKind = 'TRIP' | 'WFH';
export type TripStatus = 'DRAFT' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED';

/** `TripStore.TripRow` (BR-ATT-070). */
export interface TripRow {
  kind: TripKind;
  id: UUID;
  employmentId: UUID;
  startDate: ISODate;
  endDate: ISODate;
  startPart: string;
  endPart: string;
  durationDays: number;
  destination?: string | null;
  overseas: boolean;
  countryCode?: string | null;
  purpose?: string | null;
  projectCode?: string | null;
  reason?: string | null;
  status: TripStatus;
  workflowInstanceId?: UUID | null;
  decidedAt?: ISOInstant | null;
  cancelledAt?: ISOInstant | null;
  cancelReason?: string | null;
}

export interface TripInput {
  kind: TripKind;
  startDate: ISODate;
  endDate?: ISODate;
  startPart?: string;
  endPart?: string;
  destination?: string;
  overseas?: boolean;
  countryCode?: string;
  purpose?: string;
  projectCode?: string;
  reason?: string;
}

// ------------------------------------------------------------------------------------- confirm / sign-off

/** `TimesheetConfirmationService.MyPeriod` (BR-ATT-077). */
export interface MyPeriod {
  periodId: UUID;
  periodStart: ISODate;
  periodEnd: ISODate;
  periodStatus: string;
  enabled: boolean;
  windowFrom: ISODate;
  windowTo?: ISODate | null;
  open: boolean;
  /** Dev4 ta-p2-r2 (D-ta-dev4-08): RECONFIRM_REQUIRED after a recalculation changed the confirmed totals. */
  answer?: 'CONFIRMED' | 'DISPUTED' | 'RECONFIRM_REQUIRED' | null;
  comment?: string | null;
  correctionIds: UUID[];
  answeredAt?: ISOInstant | null;
  // Dev4 ta-p2-r3 (D-ta-r2-dev4-02): HR closed the comment-only dispute
  disputeClosedAt?: ISOInstant | null;
  disputeCloseReason?: string | null;
}

export interface Signoff {
  id: UUID;
  periodId: UUID;
  orgUnitId: UUID;
  status: 'SIGNED' | 'REVOKED';
  comment?: string | null;
  employeeCount: number;
  openExceptions: number;
  openRequests: number;
  disputedCount: number;
  signedAt?: ISOInstant | null;
  revokedAt?: ISOInstant | null;
  revokeReason?: string | null;
  /** Dev4 ta-p2-r2 (D-ta-dev4-09): revoked by the system because a recalculation changed the figures. */
  autoRevoked?: boolean;
}

/** `TimesheetSignoffService.SignoffView` (BR-ATT-078). */
export interface SignoffView {
  periodId: UUID;
  periodStatus: string;
  required: boolean;
  units: {
    orgUnitId: UUID;
    employees: number;
    openExceptions: number;
    openRequests: number;
    disputed: number;
    signoff?: Signoff | null;
    /** Dev4 ta-p2-r2 (D-ta-dev4-09): disputes still being handled; they block the sign-off. */
    openDisputes?: number;
  }[];
}

// Dev4 ta-p2-r4 (D-ta-r3-dev4-02) ------------------------------------------------------------------------------
/** `SignoffStore.Confirmation`: an employee's answer of the period as HR sees it (BR-ATT-077). */
export interface Confirmation {
  id: UUID;
  periodId: UUID;
  employmentId: UUID;
  legalEntityId: UUID;
  orgUnitId?: UUID | null;
  status: 'CONFIRMED' | 'DISPUTED' | 'RECONFIRM_REQUIRED';
  comment?: string | null;
  correctionIds: UUID[];
  answeredAt?: ISOInstant | null;
  disputeClosedAt?: ISOInstant | null;
  disputeCloseReason?: string | null;
  disputeClosedBy?: UUID | null;
  disputeClosedByName?: string | null;
}

/** A DISPUTED answer HR may close: a comment only (no correction request) and not closed yet. */
export const isClosableDispute = (c: Confirmation) =>
  c.status === 'DISPUTED' && c.correctionIds.length === 0 && !c.disputeClosedAt;
// end Dev4 ta-p2-r4

/** `PendingEscalationService.PeriodRun` (BR-ATT-084). */
export interface EscalationRun {
  periodId: UUID;
  legalEntityId: UUID;
  deadline: ISODate;
  candidates: number;
  escalated: number;
  tasksMoved: number;
  failures: string[];
}

export const mssApi = {
  dashboard: (p: { orgUnitId?: UUID; date?: ISODate }) => http.get<Dashboard>(`${BASE}/mss/dashboard`, { params: { ...p } }),
  teamCalendar: (p: { orgUnitId?: UUID; from: ISODate; to: ISODate }) =>
    http.get<TeamCalendar>(`${BASE}/team-calendar`, { params: { ...p } }),
  myTeamCalendar: (p: { from: ISODate; to: ISODate }) => http.get<TeamCalendar>(`${BASE}/me/team-calendar`, { params: { ...p } }),
  minStaffing: (orgUnitId?: UUID) => http.get<MinStaffing[]>(`${BASE}/team-min-staffing`, { params: { orgUnitId } }),
  setMinStaffing: (body: Omit<MinStaffing, 'id'>) => http.post<MinStaffing>(`${BASE}/team-min-staffing`, body),
  trips: (p: { from: ISODate; to: ISODate; kind?: TripKind; status?: TripStatus }) =>
    http.get<TripRow[]>(`${BASE}/trip-requests`, { params: { ...p } }),
  employmentTrips: (employmentId: UUID, p: { from: ISODate; to: ISODate }) =>
    http.get<TripRow[]>(`${BASE}/employments/${employmentId}/trip-requests`, { params: { ...p } }),
  requestTrip: (employmentId: UUID, body: TripInput) => http.post<TripRow>(`${BASE}/employments/${employmentId}/trip-requests`, body),
  withdrawTrip: (id: UUID, reason?: string) => http.post<TripRow>(`${BASE}/trip-requests/${id}/withdraw`, { reason: reason || null }),
  cancelTrip: (id: UUID, reason: string) => http.post<TripRow>(`${BASE}/trip-requests/${id}/cancel`, { reason }),
  myConfirmations: () => http.get<MyPeriod[]>(`${BASE}/me/timesheet-confirmations`),
  answer: (periodId: UUID, body: { action: 'CONFIRM' | 'DISPUTE'; comment?: string }) =>
    http.post<MyPeriod>(`${BASE}/me/timesheet-confirmations/${periodId}`, body),
  signoffs: (periodId: UUID) => http.get<SignoffView>(`${BASE}/attendance-periods/${periodId}/signoffs`),
  sign: (periodId: UUID, orgUnitId: UUID, comment?: string) =>
    http.post<Signoff>(`${BASE}/attendance-periods/${periodId}/signoffs`, { orgUnitId, comment: comment || null }),
  revoke: (id: UUID, reason: string) => http.post<Signoff>(`${BASE}/timesheet-signoffs/${id}/revoke`, { reason }),
  // Dev4 ta-p2-r4 (D-ta-r3-dev4-02)
  confirmations: (periodId: UUID) => http.get<Confirmation[]>(`${BASE}/attendance-periods/${periodId}/confirmations`),
  closeDispute: (id: UUID, reason: string) =>
    http.post<Confirmation>(`${BASE}/timesheet-confirmations/${id}/close-dispute`, { reason }),
  // end Dev4 ta-p2-r4
  runEscalation: (legalEntityId?: UUID) => http.post<EscalationRun[]>(`${BASE}/escalations/run`, { legalEntityId: legalEntityId ?? null }),
};
