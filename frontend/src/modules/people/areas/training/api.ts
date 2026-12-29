import { http, type ISODate, type UUID } from '@/shared/api';

export const SESSION_STATUSES = ['PLANNED', 'OPEN', 'IN_PROGRESS', 'COMPLETED', 'CANCELLED'] as const;
export type SessionStatus = (typeof SESSION_STATUSES)[number];
/** `TrainingService.setStatus`: manual moves (COMPLETED goes through the completion with results). */
export const SESSION_MOVES: Record<SessionStatus, SessionStatus[]> = {
  PLANNED: ['OPEN', 'IN_PROGRESS', 'CANCELLED'],
  OPEN: ['IN_PROGRESS', 'CANCELLED'],
  IN_PROGRESS: ['CANCELLED'],
  COMPLETED: [],
  CANCELLED: [],
};
export const COMPLIANCE_STATUSES = ['COMPLIANT', 'EXPIRING', 'EXPIRED', 'GRACE', 'MISSING'] as const;

/** `TrainingService.CourseView` (fields used here). */
export interface CourseView {
  id: UUID;
  code: string;
  name: string;
  deliveryMode: string;
  durationHours?: number | null;
  validityMonths?: number | null;
  active: boolean;
}

/** `TrainingService.SessionView`. */
export interface SessionView {
  id: UUID;
  courseId: UUID;
  courseCode: string;
  courseName: string;
  code: string;
  title: string;
  startDate: ISODate;
  endDate: ISODate;
  totalHours: number;
  capacity?: number | null;
  enrolled: number;
  costAmount?: number | null;
  currencyCode: string;
  enrolmentMode: string;
  status: SessionStatus;
  version: number;
}

/** `TrainingService.SessionInput` (create). */
export interface SessionInput {
  courseId: UUID;
  code: string;
  title: string;
  startDate: ISODate;
  endDate: ISODate;
  totalHours: number;
  capacity?: number | null;
  costAmount?: number | null;
  enrolmentMode: string;
  minAttendancePct?: number | null;
}

/** `TrainingService.EnrolmentView` (fields used here). */
export interface EnrolmentView {
  id: UUID;
  sessionId: UUID;
  sessionCode: string;
  sessionTitle: string;
  status: string;
  attendancePct?: number | null;
  resultCode?: string | null;
  startDate: ISODate;
  endDate: ISODate;
  version: number;
}

/** `TrainingBondService.BondView` (fields used here). */
export interface BondView {
  id: UUID;
  title: string;
  trainingCostAmount: number;
  currencyCode: string;
  commitmentStart: ISODate;
  commitmentEnd: ISODate;
  status: string;
  refundAmount?: number | null;
}

/** `TrainingComplianceService.ComplianceRow`. */
export interface ComplianceRow {
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  requirementCode: string;
  requirementName: string;
  courseCode: string;
  lastCompleted?: ISODate | null;
  validUntil?: ISODate | null;
  status: (typeof COMPLIANCE_STATUSES)[number];
}

/** `TrainingService.openForMe`: an open class with my own enrolment status. */
export interface OpenSession {
  session: SessionView;
  myStatus?: string | null;
}

const qs = (params: Record<string, string | undefined | null>) => {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => v && p.set(k, v));
  const s = p.toString();
  return s ? `?${s}` : '';
};

export const trainingApi = {
  courses: () => http.get<CourseView[]>('/people/training-courses?activeOnly=true'),
  sessions: (status?: string) => http.get<SessionView[]>(`/people/training-sessions${qs({ status })}`),
  createSession: (body: SessionInput) => http.post<SessionView>('/people/training-sessions', body),
  setStatus: (id: UUID, status: SessionStatus, version: number) =>
    http.post<SessionView>(`/people/training-sessions/${id}/status`, { status, version }),
  compliance: (asOf?: ISODate, status?: string) => http.get<ComplianceRow[]>(`/people/training-compliance${qs({ asOf, status })}`),
  complianceExport: (asOf?: ISODate, status?: string) => http.download(`/people/training-compliance/export${qs({ asOf, status })}`),
  openForMe: () => http.get<OpenSession[]>('/people/me/training-sessions'),
  enrol: (sessionId: UUID, note?: string) => http.post<EnrolmentView>(`/people/me/training-sessions/${sessionId}/enrol`, { note }),
  withdraw: (enrolmentId: UUID) => http.post<EnrolmentView>(`/people/me/training-enrolments/${enrolmentId}/withdraw`),
  myEnrolments: () => http.get<EnrolmentView[]>('/people/me/training-enrolments'),
  myBonds: () => http.get<BondView[]>('/people/me/training-bonds'),
};
