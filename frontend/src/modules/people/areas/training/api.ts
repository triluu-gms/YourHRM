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

export const DELIVERY_MODES = ['INTERNAL', 'EXTERNAL'] as const;
export const ENROLMENT_MODES = ['NOMINATION', 'SELF_SERVICE', 'BOTH'] as const;
export const BOND_STATUSES = ['DRAFT', 'ACTIVE', 'REFUND_REVIEW', 'REFUND_REQUESTED', 'WAIVED', 'CANCELLED'] as const;
export const REFUND_METHODS = ['PRO_RATA', 'FULL'] as const;

/** `TrainingService.CourseView`. */
export interface CourseView {
  id: UUID;
  code: string;
  name: string;
  category?: string | null;
  deliveryMode: string;
  provider?: string | null;
  durationHours?: number | null;
  defaultCostAmount?: number | null;
  currencyCode?: string | null;
  validityMonths?: number | null;
  issuesCertificate?: boolean;
  certificateTypeCode?: string | null;
  safetyTraining?: boolean;
  safetyGroupCode?: string | null;
  description?: string | null;
  active: boolean;
  version?: number;
}

/** `TrainingService.CourseInput` (the code is fixed after creation). */
export interface CourseInput {
  code: string;
  name: string;
  category?: string | null;
  deliveryMode: string;
  provider?: string | null;
  durationHours?: number | null;
  defaultCostAmount?: number | null;
  currencyCode?: string | null;
  validityMonths?: number | null;
  issuesCertificate: boolean;
  certificateTypeCode?: string | null;
  safetyTraining: boolean;
  safetyGroupCode?: string | null;
  description?: string | null;
  active: boolean;
  version?: number | null;
}

/** `TrainingService.SessionView`. */
export interface SessionView {
  id: UUID;
  courseId: UUID;
  courseCode: string;
  courseName: string;
  legalEntityId?: UUID | null;
  code: string;
  title: string;
  deliveryMode?: string | null;
  provider?: string | null;
  trainerEmploymentId?: UUID | null;
  trainerName?: string | null;
  locationText?: string | null;
  startDate: ISODate;
  endDate: ISODate;
  totalHours: number;
  capacity?: number | null;
  minAttendancePct?: number | null;
  enrolled: number;
  costAmount?: number | null;
  currencyCode: string;
  enrolmentMode: string;
  status: SessionStatus;
  version: number;
}

/** `TrainingService.SessionInput` (create; on update the course and code are kept). */
export interface SessionInput {
  courseId: UUID;
  code: string;
  title: string;
  legalEntityId?: UUID | null;
  deliveryMode?: string | null;
  provider?: string | null;
  trainerEmploymentId?: UUID | null;
  trainerName?: string | null;
  locationText?: string | null;
  currencyCode?: string | null;
  version?: number | null;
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
  personId?: UUID;
  employmentId?: UUID;
  employeeNo?: string;
  employeeName?: string;
  source?: string;
  status: string;
  attendedHours?: number | null;
  attendancePct?: number | null;
  score?: number | null;
  resultCode?: string | null;
  certificateId?: UUID | null;
  trainingRecordId?: UUID | null;
  note?: string | null;
  startDate: ISODate;
  endDate: ISODate;
  version: number;
}

/** `TrainingBondService.BondView` (fields used here). */
export interface BondView {
  id: UUID;
  employmentId?: UUID;
  employeeNo?: string;
  employeeName?: string;
  sessionId?: UUID | null;
  commitmentMonths?: number;
  refundMethod?: string;
  signedDate?: ISODate | null;
  terminationDate?: ISODate | null;
  waiverReason?: string | null;
  version?: number;
  title: string;
  trainingCostAmount: number;
  currencyCode: string;
  commitmentStart: ISODate;
  commitmentEnd: ISODate;
  status: string;
  refundAmount?: number | null;
}

/** `TrainingBondService.BondInput`. */
export interface BondInput {
  employmentId: UUID;
  sessionId?: UUID | null;
  enrolmentId?: UUID | null;
  title: string;
  trainingCostAmount: number;
  currencyCode?: string | null;
  commitmentMonths: number;
  commitmentStart: ISODate;
  refundMethod: string;
}

/** `TrainingService.AttendanceLine` / `ResultLine` / `Completed`. */
export interface AttendanceLine {
  enrolmentId: UUID;
  date: ISODate;
  hours?: number | null;
  present: boolean;
}
export interface ResultLine {
  enrolmentId: UUID;
  resultCode?: 'PASS' | 'FAIL' | null;
  score?: number | null;
  note?: string | null;
}
export interface Completed {
  session: SessionView;
  passed: number;
  failed: number;
  certificates: number;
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
  allCourses: () => http.get<CourseView[]>('/people/training-courses'),
  createCourse: (body: CourseInput) => http.post<CourseView>('/people/training-courses', body),
  updateCourse: (id: UUID, body: CourseInput) => http.put<CourseView>(`/people/training-courses/${id}`, body),
  session: (id: UUID) => http.get<SessionView>(`/people/training-sessions/${id}`),
  updateSession: (id: UUID, body: SessionInput) => http.put<SessionView>(`/people/training-sessions/${id}`, body),
  enrolments: (id: UUID) => http.get<EnrolmentView[]>(`/people/training-sessions/${id}/enrolments`),
  nominate: (id: UUID, employmentIds: UUID[]) => http.post<EnrolmentView[]>(`/people/training-sessions/${id}/enrolments`, { employmentIds }),
  withdrawEnrolment: (enrolmentId: UUID) => http.post<EnrolmentView>(`/people/training-enrolments/${enrolmentId}/withdraw`),
  attendance: (id: UUID, lines: AttendanceLine[]) => http.put<EnrolmentView[]>(`/people/training-sessions/${id}/attendance`, lines),
  results: (id: UUID, lines: ResultLine[]) => http.put<EnrolmentView[]>(`/people/training-sessions/${id}/results`, lines),
  complete: (id: UUID, version: number) => http.post<Completed>(`/people/training-sessions/${id}/complete`, { version }),
  bonds: (status?: string) => http.get<BondView[]>(`/people/training-bonds${qs({ status })}`),
  createBond: (body: BondInput) => http.post<BondView>('/people/training-bonds', body),
  signBond: (id: UUID, signedDate: ISODate, version: number) => http.post<BondView>(`/people/training-bonds/${id}/sign`, { signedDate, documentId: null, version }),
  cancelBond: (id: UUID, version: number) => http.post<BondView>(`/people/training-bonds/${id}/cancel`, { version }),
  requestRefund: (id: UUID, version: number) => http.post<BondView>(`/people/training-bonds/${id}/request-refund`, { version }),
  waiveBond: (id: UUID, reason: string, version: number) => http.post<BondView>(`/people/training-bonds/${id}/waive`, { reason, version }),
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
