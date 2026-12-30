import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

const BASE = '/recruitment';

// ------------------------------------------------------------------------------------------------ pre-boarding

/** `PreboardingService.ItemView`. */
export interface PreboardingItem {
  id: UUID;
  itemTypeCode: string;
  nameVi: string;
  nameEn?: string | null;
  valueKind: string;
  handoffGroup: string;
  requiresDocument: boolean;
  mandatory: boolean;
  sensitive: boolean;
  valueLast4?: string | null;
  hasValue?: boolean;
  documentId?: UUID | null;
  status: 'PENDING' | 'SUBMITTED' | 'VERIFIED' | 'REJECTED' | 'WAIVED';
  rejectionReason?: string | null;
  verifiedAt?: ISOInstant | null;
}

/** `PreboardingService.ChecklistView`. */
export interface Checklist {
  applicationId: UUID;
  candidateId?: UUID;
  applicationStatus?: string;
  preboardingStatus: string;
  ready: boolean;
  items: PreboardingItem[];
}

// ------------------------------------------------------------------------------------------------ hand-off

export type PeopleStatus = 'PENDING' | 'ACCEPTED' | 'FAILED' | 'CANCELLED' | 'WITHDRAWN';
export const PEOPLE_STATUSES: PeopleStatus[] = ['PENDING', 'FAILED', 'ACCEPTED', 'CANCELLED', 'WITHDRAWN'];

/** `HandoffStore.Handoff`. */
export interface Handoff {
  id: UUID;
  handoffType: 'NEW_HIRE' | 'INTERNAL_TRANSFER' | string;
  candidateId: UUID;
  candidateName: string;
  applicationId: UUID;
  offerId: UUID;
  offerVersion: number;
  requisitionId: UUID;
  requisitionCode?: string | null;
  legalEntityId?: UUID | null;
  orgUnitId?: UUID | null;
  lastEventType?: string | null;
  amendSeq: number;
  resendCount: number;
  sentAt?: ISOInstant | null;
  peopleStatus: PeopleStatus;
  peopleStatusAt?: ISOInstant | null;
  peopleErrorCode?: string | null;
  peopleErrorMessage?: string | null;
  employmentId?: UUID | null;
  workPermitRequired: boolean;
  workPermitStatusCode?: string | null;
  hrOverrideReason?: string | null;
  startDate?: ISODate | null;
  startedOn?: ISODate | null;
  createdAt: ISOInstant;
}

export interface HireCommand {
  overrideReason?: string | null;
  workPermitStatusCode?: string | null;
}

// ------------------------------------------------------------------------------------------------ referrals

export type QualifyingCondition = 'HIRED' | 'PASSED_PROBATION' | 'DAYS_AFTER_START';
export const QUALIFYING_CONDITIONS: QualifyingCondition[] = ['HIRED', 'PASSED_PROBATION', 'DAYS_AFTER_START'];

/** `ReferralService.ProgramView`. */
export interface ReferralProgram {
  id: UUID;
  code: string;
  name: string;
  bonusAmount: number;
  currencyCode: string;
  componentCode?: string | null;
  qualifyingCondition: QualifyingCondition;
  qualifyingDays?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  status: 'DRAFT' | 'ACTIVE' | 'INACTIVE';
}

export interface ProgramCommand {
  name: string;
  bonusAmount: number;
  componentCode?: string | null;
  qualifyingCondition: QualifyingCondition;
  qualifyingDays?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  status?: string;
}

/** The referrer's coarse stage (`ReferralService.stage`). */
export type ReferralStage = 'SUBMITTED' | 'IN_PROCESS' | 'HIRED' | 'BONUS_PENDING' | 'BONUS_PAID' | 'CLOSED';

/** `ReferralService.MyReferral`. */
export interface MyReferral {
  id: UUID;
  candidateName: string;
  openingTitle: string;
  submittedAt: ISOInstant;
  stage: ReferralStage;
  bonusAmount?: number | null;
}

export interface SubmitReferral {
  jobOpeningId: UUID;
  fullName: string;
  familyName?: string;
  givenName?: string;
  email?: string;
  phone?: string;
  relationshipCode?: string;
}

/** `ReferralService.ReferralView`. */
export interface Referral {
  id: UUID;
  programCode?: string | null;
  referrerEmploymentId: UUID;
  candidateId: UUID;
  candidateName: string;
  jobOpeningId: UUID;
  openingTitle: string;
  applicationId?: UUID | null;
  applicationStatus?: string | null;
  status: string;
  submittedAt: ISOInstant;
  qualifiedAt?: ISOInstant | null;
  bonusAmount?: number | null;
  bonusPaidAt?: ISOInstant | null;
  notQualifiedReason?: string | null;
}

// ------------------------------------------------------------------------------------------------ cost / reports

export const COST_CATEGORIES = ['JOB_BOARD', 'AGENCY', 'ASSESSMENT', 'EVENT', 'ADVERTISING', 'OTHER'] as const;
export type CostCategory = (typeof COST_CATEGORIES)[number] | 'REFERRAL_BONUS';

/** `CostService.CostView`. */
export interface Cost {
  id: UUID;
  category: CostCategory;
  amount: number;
  currencyCode: string;
  incurredOn: ISODate;
  requisitionId?: UUID | null;
  jobOpeningId?: UUID | null;
  referralId?: UUID | null;
  sourceChannel?: string | null;
  vendorName?: string | null;
  description?: string | null;
  status: 'ACTIVE' | 'VOIDED';
  voidReason?: string | null;
}

export interface CostCommand {
  category: CostCategory;
  amount: number;
  incurredOn: ISODate;
  jobOpeningId?: UUID | null;
  sourceChannel?: string | null;
  vendorName?: string | null;
  description?: string | null;
}

export const REPORT_CODES = ['source-effectiveness', 'cost', 'referrals', 'diversity', 'quality-of-hire', 'privacy'] as const;
export type ReportCode = (typeof REPORT_CODES)[number];

/** R-13 grouping (D-rec-int-07): by source channel (default) or by the opening's recruiter. */
export const QUALITY_DIMENSIONS = ['source', 'recruiter'] as const;
export type QualityDimension = (typeof QUALITY_DIMENSIONS)[number];

/** `HiringReports.Report`. */
export interface Report {
  code: string;
  from: ISODate;
  to: ISODate;
  totals: Record<string, unknown>;
  rows: Record<string, unknown>[];
  notes: string[];
}

// ------------------------------------------------------------------------------------------------ privacy

/** `CandidatePrivacyService.Hold`. */
export interface LegalHold {
  id: UUID;
  candidateId: UUID;
  reason: string;
  reviewOn: ISODate;
  placedAt: ISOInstant;
  releasedAt?: ISOInstant | null;
  releaseReason?: string | null;
}

/** `CandidatePrivacyService.RetentionResult`. */
export interface RetentionResult {
  asOf: ISODate;
  dryRun: boolean;
  eligible: number;
  applied: number;
  held: number;
  candidates: UUID[];
}

/**
 * `CandidatePrivacyService.CalendarEventRef` (D-rec-r2-dev2-05): a Google / M365 event created for an interview, which
 * the DPO deletes by hand until the SaaS calendar connector can. No candidate PII.
 */
export interface CalendarEventRef {
  interviewId: UUID;
  provider: string;
  externalEventId: string;
  scheduledStartAt?: ISOInstant | null;
  scheduledEndAt?: ISOInstant | null;
  interviewStatus: string;
}

/** `CandidatePrivacyService.Anonymised`. */
export interface AnonymiseResult {
  status: 'DONE' | 'HELD' | 'ALREADY';
  cleared: string[];
  retained: string[];
  calendarEvents: CalendarEventRef[];
}

/** `CandidatePrivacyService.Leftovers`: what the DPO still deletes by hand. */
export interface PrivacyLeftovers {
  candidateId: UUID;
  candidateStatus: string;
  documents: number;
  calendarEvents: CalendarEventRef[];
}

export const hiringApi = {
  checklist: (applicationId: UUID) => http.get<Checklist>(`${BASE}/applications/${applicationId}/preboarding`),
  openChecklist: (applicationId: UUID) => http.post<Checklist>(`${BASE}/applications/${applicationId}/preboarding/open`),
  portalLink: (applicationId: UUID) =>
    http.post<{ link: string }>(`${BASE}/applications/${applicationId}/preboarding/portal-link`),
  verifyItem: (itemId: UUID) => http.post<Checklist>(`${BASE}/preboarding-items/${itemId}/verify`),
  rejectItem: (itemId: UUID, reason: string) => http.post<Checklist>(`${BASE}/preboarding-items/${itemId}/reject`, { reason }),
  waiveItem: (itemId: UUID, reason: string) => http.post<Checklist>(`${BASE}/preboarding-items/${itemId}/waive`, { reason }),

  hire: (applicationId: UUID, body: HireCommand) => http.post<Handoff>(`${BASE}/applications/${applicationId}/hire`, body),
  handoffs: (status?: PeopleStatus[]) => http.get<Handoff[]>(`${BASE}/hire-handoffs`, { params: { status } }),
  resend: (hireId: UUID) => http.post<Handoff>(`${BASE}/hire-handoffs/${hireId}/resend`),
  withdraw: (hireId: UUID, reasonCode: string) =>
    http.post<Handoff>(`${BASE}/hire-handoffs/${hireId}/withdraw`, { reasonCode }),

  programs: () => http.get<ReferralProgram[]>(`${BASE}/referral-programs`),
  activePrograms: () => http.get<ReferralProgram[]>(`${BASE}/referral-programs/active`),
  saveProgram: (code: string, body: ProgramCommand) => http.put<ReferralProgram>(`${BASE}/referral-programs/${code}`, body),
  myReferrals: () => http.get<MyReferral[]>(`${BASE}/referrals/mine`),
  submitReferral: (body: SubmitReferral) => http.post<MyReferral>(`${BASE}/referrals`, body),
  referrals: (status?: string) => http.get<Referral[]>(`${BASE}/referrals`, { params: { status } }),
  acceptReferral: (id: UUID) => http.post<Referral>(`${BASE}/referrals/${id}/accept`),
  rejectReferral: (id: UUID, reason: string) => http.post<Referral>(`${BASE}/referrals/${id}/reject`, { reason }),

  costs: (params: { from?: ISODate; to?: ISODate; category?: string }) => http.get<Cost[]>(`${BASE}/costs`, { params }),
  createCost: (body: CostCommand) => http.post<Cost>(`${BASE}/costs`, body),
  voidCost: (id: UUID, reason: string) => http.post<Cost>(`${BASE}/costs/${id}/void`, { reason }),
  report: (code: ReportCode, from: ISODate, to: ISODate, dimension?: QualityDimension) =>
    http.get<Report>(`${BASE}/reports/${code}`, { params: code === 'quality-of-hire' && dimension ? { from, to, dimension } : { from, to } }),

  holds: (activeOnly = true) => http.get<LegalHold[]>(`${BASE}/legal-holds`, { params: { activeOnly } }),
  placeHold: (candidateId: UUID, reason: string, reviewOn?: ISODate | null) =>
    http.post<LegalHold>(`${BASE}/candidates/${candidateId}/legal-holds`, { reason, reviewOn }),
  releaseHold: (holdId: UUID, reason: string) => http.post<LegalHold>(`${BASE}/legal-holds/${holdId}/release`, { reason }),
  retention: (dryRun: boolean) =>
    http.post<RetentionResult>(`${BASE}/privacy/retention/run`, undefined, { params: { dryRun } }),
  leftovers: (candidateId: UUID) => http.get<PrivacyLeftovers>(`${BASE}/candidates/${candidateId}/privacy/leftovers`),
  anonymise: (candidateId: UUID) => http.post<AnonymiseResult>(`${BASE}/candidates/${candidateId}/anonymise`),
  /** A candidate-portal link of purpose PRIVACY: the candidate reviews and changes their consents (BR-REC-059, P2C). */
  privacyPortalLink: (candidateId: UUID) => http.post<{ link: string }>(`${BASE}/candidates/${candidateId}/privacy/portal-link`),
};
