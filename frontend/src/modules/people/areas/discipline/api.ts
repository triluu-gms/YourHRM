import { http, type ISODate, type Page, type UUID } from '@/shared/api';

export type CaseStatus = 'OPEN' | 'HEARING' | 'PENDING_APPROVAL' | 'DECIDED' | 'EXPUNGED' | 'CLOSED' | 'CANCELLED';
export const CASE_STATUSES: CaseStatus[] = ['OPEN', 'HEARING', 'PENDING_APPROVAL', 'DECIDED', 'EXPUNGED', 'CLOSED', 'CANCELLED'];
export type ViolationCategory = 'GENERAL' | 'FINANCE_ASSET_SECRET';
export const VIOLATION_CATEGORIES: ViolationCategory[] = ['GENERAL', 'FINANCE_ASSET_SECRET'];
/** `DisciplineRules.SANCTIONS`: no fine or pay cut exists (Labour Code art. 127). */
export type Sanction = 'REPRIMAND' | 'EXTEND_RAISE' | 'DEMOTION' | 'DISMISSAL';
export const SANCTIONS: Sanction[] = ['REPRIMAND', 'EXTEND_RAISE', 'DEMOTION', 'DISMISSAL'];
export type RewardType = 'CASH' | 'CERTIFICATE' | 'TITLE' | 'IN_KIND';
export const REWARD_TYPES: RewardType[] = ['CASH', 'CERTIFICATE', 'TITLE', 'IN_KIND'];
export type RewardLevel = 'COMPANY' | 'STATE' | 'OTHER';
export const REWARD_LEVELS: RewardLevel[] = ['COMPANY', 'STATE', 'OTHER'];
export type RewardStatus = 'DRAFT' | 'PENDING_APPROVAL' | 'APPROVED' | 'PAID' | 'CANCELLED';
/** Hearing participant roles; the backend requires an EMPLOYEE and a UNION_REP (or the union note). */
export const ATTENDEE_ROLES = ['EMPLOYEE', 'UNION_REP', 'EMPLOYER_REP', 'GUARDIAN', 'LAWYER', 'WITNESS', 'OTHER'] as const;
export type AttendeeRole = (typeof ATTENDEE_ROLES)[number];
export type SuspensionStatus = 'ACTIVE' | 'ENDED' | 'CANCELLED';
/** `WorkSuspensionService.OUTCOMES`: NOT_DISCIPLINED gives the full salary back for the period. */
export const SUSPENSION_OUTCOMES = ['NOT_DISCIPLINED', 'DISCIPLINED', 'DISMISSED'] as const;
export type SuspensionOutcome = (typeof SUSPENSION_OUTCOMES)[number];
export type LiabilityStatus = 'DRAFT' | 'PENDING_APPROVAL' | 'APPROVED' | 'SETTLED' | 'CANCELLED';

/** `DisciplineService.Attendee`. */
export interface Attendee {
  role: AttendeeRole | string;
  fullName: string;
  employmentId?: UUID | null;
  attended?: boolean | null;
  note?: string | null;
}

/** `DisciplineService.CaseView`. */
export interface CaseView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  legalEntityId?: UUID | null;
  violationDate: ISODate;
  violationCategory: ViolationCategory;
  discoveredDate?: ISODate | null;
  ruleReference?: string | null;
  description?: string | null;
  evidenceNote?: string | null;
  limitationDeadline?: ISODate | null;
  limitationExtendedTo?: ISODate | null;
  limitationExtensionReason?: string | null;
  hearingDate?: ISODate | null;
  hearingLocation?: string | null;
  invitationSentOn?: ISODate | null;
  hearingMinutesDocumentId?: UUID | null;
  unionRepresentativeNote?: string | null;
  attendees?: Attendee[];
  sanctionCode?: Sanction | null;
  sanctionMonths?: number | null;
  sanctionFrom?: ISODate | null;
  sanctionTo?: ISODate | null;
  decisionDate?: ISODate | null;
  decisionId?: UUID | null;
  decisionNo?: string | null;
  expungeDate?: ISODate | null;
  expungedOn?: ISODate | null;
  expungeKind?: 'AUTO' | 'EARLY' | string | null;
  expungeNote?: string | null;
  status: CaseStatus;
  cancelReason?: string | null;
  /** CLOSED: a dismissal decided, or closed after the hearing without a sanction (P2C Dev8, gap 4). */
  closedOn?: ISODate | null;
  closeReason?: string | null;
  version: number;
}

export interface NewCase {
  employmentId: UUID;
  violationDate: ISODate;
  violationCategory: ViolationCategory;
  discoveredDate?: ISODate | null;
  ruleReference?: string | null;
  description: string;
  evidenceNote?: string | null;
}

/** `DisciplineService.Hearing` (BR-PPL-080): replaces the attendee list each time. */
export interface Hearing {
  hearingDate: ISODate;
  hearingLocation?: string | null;
  invitationSentOn?: ISODate | null;
  hearingMinutesDocumentId?: UUID | null;
  unionRepresentativeNote?: string | null;
  attendees: Attendee[];
  version: number;
}

/** `DisciplineService.Proposal` (BR-PPL-080/081). */
export interface Proposal {
  sanctionCode: Sanction;
  sanctionMonths?: number | null;
  sanctionFrom?: ISODate | null;
  decisionDate?: ISODate | null;
  forbiddenPeriodEnd?: ISODate | null;
  limitationExtendedTo?: ISODate | null;
  limitationExtensionReason?: string | null;
  signatoryName?: string | null;
  signatoryTitle?: string | null;
  version: number;
}

/** `WorkSuspensionService.SuspensionView` (BR-PPL-082). */
export interface SuspensionView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  caseId?: UUID | null;
  fromDate: ISODate;
  toDate: ISODate;
  days: number;
  specialCase: boolean;
  specialReason?: string | null;
  advancePct?: number | null;
  reason: string;
  decisionId?: UUID | null;
  decisionNo?: string | null;
  status: SuspensionStatus;
  endedOn?: ISODate | null;
  outcome?: SuspensionOutcome | null;
  /** Why a CANCELLED suspension was cancelled (P2C Dev8, gap 2). */
  cancelReason?: string | null;
  version: number;
}

export interface NewSuspension {
  employmentId: UUID;
  caseId?: UUID | null;
  fromDate: ISODate;
  toDate: ISODate;
  specialCase: boolean;
  specialReason?: string | null;
  reason: string;
  signatoryName?: string | null;
  signatoryTitle?: string | null;
}

/** `LiabilityRules.Instalment`. */
export interface Instalment {
  seq: number;
  payMonth: ISODate;
  amount: number;
}

/** `LiabilityService.LiabilityView` (BR-PPL-083). */
export interface LiabilityView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  disciplineCaseId?: UUID | null;
  offboardingAssetId?: UUID | null;
  incidentDate: ISODate;
  description: string;
  damageAmount: number;
  compensationAmount: number;
  currencyCode: string;
  monthlyAmount: number;
  firstPayMonth: ISODate;
  instalmentCount: number;
  capPct?: number | null;
  capAmount?: number | null;
  capWarning: boolean;
  decisionId?: UUID | null;
  decisionNo?: string | null;
  status: LiabilityStatus;
  cancelReason?: string | null;
  plan: Instalment[];
  version: number;
}

export interface NewLiability {
  employmentId: UUID;
  disciplineCaseId?: UUID | null;
  offboardingAssetId?: UUID | null;
  incidentDate: ISODate;
  description: string;
  damageAmount: number;
  compensationAmount: number;
  monthlyAmount: number;
  firstPayMonth: ISODate;
}

export interface Signatory {
  signatoryName?: string | null;
  signatoryTitle?: string | null;
  version: number;
}

/** `RewardService.RewardView`; `amount` is null and `amountMasked` true without `hr.compensation.view`. */
export interface RewardView {
  id: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  rewardType: RewardType;
  rewardLevel: RewardLevel;
  title: string;
  amount?: number | null;
  amountMasked: boolean;
  currencyCode: string;
  taxable: boolean;
  targetPayMonth?: ISODate | null;
  decisionNo?: string | null;
  status: RewardStatus;
  version: number;
}

export interface NewReward {
  employmentId: UUID;
  rewardType: RewardType;
  rewardLevel: RewardLevel;
  title: string;
  amount?: number | null;
  taxable: boolean;
  targetPayMonth?: ISODate | null;
}

/** `DisciplineSupport.ListFilter`: the tenant-wide lists of suspensions and liabilities (P2C Dev8, gap 1). */
export interface ListFilter {
  status?: string;
  employmentId?: UUID;
  legalEntityId?: UUID;
  q?: string;
  from?: ISODate;
  to?: ISODate;
  page?: number;
  size?: number;
}

export const LIABILITY_STATUSES: LiabilityStatus[] = ['DRAFT', 'PENDING_APPROVAL', 'APPROVED', 'SETTLED', 'CANCELLED'];
export const SUSPENSION_STATUSES: SuspensionStatus[] = ['ACTIVE', 'ENDED', 'CANCELLED'];

export const disciplineApi = {
  cases: (status?: CaseStatus) => http.get<CaseView[]>('/people/discipline-cases', { params: { status } }),
  openCase: (body: NewCase) => http.post<CaseView>('/people/discipline-cases', body),
  case: (id: UUID) => http.get<CaseView>(`/people/discipline-cases/${id}`),
  casesOf: (employmentId: UUID) => http.get<CaseView[]>(`/people/employments/${employmentId}/discipline-cases`),
  hearing: (id: UUID, body: Hearing) => http.post<CaseView>(`/people/discipline-cases/${id}/hearing`, body),
  propose: (id: UUID, body: Proposal) => http.post<CaseView>(`/people/discipline-cases/${id}/proposal`, body),
  cancelCase: (id: UUID, reason: string, version: number) =>
    http.post<CaseView>(`/people/discipline-cases/${id}/cancel`, { reason, version }),
  expunge: (id: UUID, reason: string, version: number) =>
    http.post<CaseView>(`/people/discipline-cases/${id}/expunge`, { reason, version }),
  /** Closes a heard case without a sanction (P2C Dev8, gap 4). */
  closeCase: (id: UUID, reason: string, version: number) =>
    http.post<CaseView>(`/people/discipline-cases/${id}/close`, { reason, version }),
  /** Uploads the signed hearing minutes (P2C Dev8, gap 3). */
  uploadMinutes: (id: UUID, file: File, version: number) => {
    const form = new FormData();
    form.append('file', file);
    form.append('version', String(version));
    return http.post<CaseView>(`/people/discipline-cases/${id}/minutes`, form);
  },

  suspensions: (f: ListFilter) => http.get<Page<SuspensionView>>('/people/work-suspensions', { params: { ...f } }),
  suspensionsOf: (employmentId: UUID) => http.get<SuspensionView[]>(`/people/employments/${employmentId}/work-suspensions`),
  suspend: (body: NewSuspension) => http.post<SuspensionView>('/people/work-suspensions', body),
  endSuspension: (id: UUID, endedOn: ISODate | null, outcome: SuspensionOutcome, version: number) =>
    http.post<SuspensionView>(`/people/work-suspensions/${id}/end`, { endedOn, outcome, version }),
  cancelSuspension: (id: UUID, reason: string, version: number) =>
    http.post<SuspensionView>(`/people/work-suspensions/${id}/cancel`, { reason, version }),

  liabilities: (f: ListFilter) => http.get<Page<LiabilityView>>('/people/liabilities', { params: { ...f } }),
  liabilitiesOf: (employmentId: UUID) => http.get<LiabilityView[]>(`/people/employments/${employmentId}/liabilities`),
  liability: (id: UUID) => http.get<LiabilityView>(`/people/liabilities/${id}`),
  createLiability: (body: NewLiability) => http.post<LiabilityView>('/people/liabilities', body),
  submitLiability: (id: UUID, body: Signatory) => http.post<LiabilityView>(`/people/liabilities/${id}/submit`, body),
  cancelLiability: (id: UUID, reason: string, version: number) =>
    http.post<LiabilityView>(`/people/liabilities/${id}/cancel`, { reason, version }),

  rewards: (status?: RewardStatus) => http.get<RewardView[]>('/people/rewards', { params: { status } }),
  createReward: (body: NewReward) => http.post<RewardView>('/people/rewards', body),
  submitReward: (id: UUID, version: number) => http.post<RewardView>(`/people/rewards/${id}/submit`, { version }),
  cancelReward: (id: UUID, reason: string | null, version: number) =>
    http.post<RewardView>(`/people/rewards/${id}/cancel`, { reason, version }),
};
