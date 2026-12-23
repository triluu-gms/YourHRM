import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Requests filed in T&A self-service (`EssRequestController`, BRD review 2026-12-07 Q5): a correction of my own day
 * (BR-ATT-036) and my overtime (BR-ATT-040). The employee is always the caller; `employmentId` only picks one of my
 * own concurrent employments (omitted = the backend's default).
 */

export const CORRECTION_TYPES = ['MISSING_PUNCH', 'WRONG_TIME', 'FORGOT_CHECKIN', 'CLIENT_SITE', 'CODE_CHANGE'] as const;
export type CorrectionType = (typeof CORRECTION_TYPES)[number];

/** `AttendanceEssService.Label`. */
export interface CodeLabel {
  code: string;
  label: string;
}

/** `EssRequestController.MyCorrectionRequest`. */
export interface MyCorrectionBody {
  employmentId?: UUID;
  workDate: ISODate;
  correctionType: CorrectionType | string;
  requestedIn?: ISOInstant | null;
  requestedOut?: ISOInstant | null;
  requestedCode?: string | null;
  reasonText: string;
  /** Correction evidence of the employment (`ATT_CORRECTION_EVIDENCE` Core documents), kept on the correction. */
  attachmentDocumentIds?: UUID[] | null;
}

/** `TimesheetStore.CorrectionRow` (fields the ESS confirmation needs). */
export interface MyCorrectionRow {
  id: UUID;
  workDate: ISODate;
  correctionType: string;
  status: string;
  workflowInstanceId?: UUID | null;
}

/** `OvertimeService.Finding`. */
export interface OtFinding {
  code: string;
  severity: 'BLOCK' | 'WARN' | string;
  message: string;
  data?: Record<string, unknown> | null;
}

/** `OvertimeService.RequestView` (fields shown in ESS). */
export interface MyOvertimeRequest {
  id: UUID;
  employmentId: UUID;
  workDate: ISODate;
  plannedStartAt: ISOInstant;
  plannedEndAt: ISOInstant;
  plannedMinutes: number;
  reason?: string | null;
  status: 'DRAFT' | 'PENDING' | 'APPROVED' | 'REJECTED' | 'CANCELLED' | string;
  employeeConsent: boolean;
  consentMethod?: string | null;
  consentAt?: ISOInstant | null;
  workflowInstanceId?: UUID | null;
  decidedAt?: ISOInstant | null;
  /** Dev3 ta-p2: detected from punches (BR-ATT-043), overtime pay or time off in lieu (BR-ATT-050). */
  source?: 'PRE_APPROVAL' | 'DETECTED' | null;
  compChoice?: 'PAY' | 'TOIL' | null;
}

/** `OvertimeService.Outcome`. */
export interface OvertimeOutcome {
  request: MyOvertimeRequest;
  submitted: boolean;
  findings: OtFinding[];
}

/** `EssRequestController.MyOvertimeRequest`; times are local `HH:mm`, an end not after the start is the next day. */
export interface MyOvertimeBody {
  employmentId?: UUID;
  workDate: ISODate;
  startTime: string;
  endTime: string;
  reason?: string;
}

const ME = '/attendance/me';

export const essRequestsApi = {
  requestableCodes: (lang?: string) => http.get<CodeLabel[]>(`${ME}/requestable-codes`, { params: { lang } }),
  requestCorrection: (body: MyCorrectionBody) => http.post<MyCorrectionRow>(`${ME}/timesheet-corrections`, body),
  overtimeRequests: (p: { employmentId?: UUID; from: ISODate; to: ISODate }) =>
    http.get<MyOvertimeRequest[]>(`${ME}/overtime-requests`, { params: { ...p } }),
  registerOvertime: (body: MyOvertimeBody) => http.post<OvertimeOutcome>(`${ME}/overtime-requests`, body),
  consent: (id: UUID) => http.post<OvertimeOutcome>(`${ME}/overtime-requests/${id}/consent`),
  decline: (id: UUID, reason?: string) => http.post<MyOvertimeRequest>(`${ME}/overtime-requests/${id}/decline`, { reason }),
};
