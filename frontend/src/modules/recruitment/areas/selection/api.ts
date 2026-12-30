import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

const BASE = '/recruitment';

// ------------------------------------------------------------------------------------------------ codes

/** `rec.interview.status`. */
export type InterviewStatus = 'PROPOSED' | 'SCHEDULED' | 'RESCHEDULED' | 'COMPLETED' | 'CANCELLED' | 'NO_SHOW';
/** `InterviewService.TYPES`. */
export const INTERVIEW_TYPES = ['ONSITE', 'PHONE', 'VIDEO'] as const;
export type InterviewType = (typeof INTERVIEW_TYPES)[number];
/** `InterviewService.ROLES`. */
export const PANEL_ROLES = ['LEAD', 'INTERVIEWER', 'OBSERVER'] as const;
export type PanelRole = (typeof PANEL_ROLES)[number];
/** `rec.scorecard.overall_recommendation`. */
export const RECOMMENDATIONS = ['STRONG_NO', 'NO', 'YES', 'STRONG_YES'] as const;
export type Recommendation = (typeof RECOMMENDATIONS)[number];
/** `rec.offer.status`. */
export type OfferStatus =
  | 'DRAFT'
  | 'PENDING_APPROVAL'
  | 'APPROVED'
  | 'REJECTED'
  | 'SENT'
  | 'ACCEPTED'
  | 'DECLINED'
  | 'CHANGE_REQUESTED'
  | 'EXPIRED'
  | 'WITHDRAWN'
  | 'RENEGED'
  | 'SUPERSEDED';
/** Statuses an offer can be renegotiated from (a new version). */
export const RENEGOTIABLE: OfferStatus[] = ['REJECTED', 'CHANGE_REQUESTED', 'DECLINED', 'EXPIRED', 'WITHDRAWN'];
export const OFFER_RESPONSES = ['ACCEPT', 'DECLINE', 'REQUEST_CHANGE'] as const;
/** The five fixed decline reasons (REC-P2C-05); OTHER needs a comment of 1..500 characters. */
export const DECLINE_REASONS = ['SALARY', 'OTHER_OFFER', 'LOCATION', 'PERSONAL', 'OTHER'] as const;
export type OfferResponse = (typeof OFFER_RESPONSES)[number];

// ------------------------------------------------------------------------------------------------ interviews

export interface Slot {
  start: ISOInstant;
  end: ISOInstant;
}

export interface PanelView {
  id: UUID;
  userAccountId: UUID;
  employmentId: UUID | null;
  displayName: string | null;
  panelRole: PanelRole;
  responseStatus: string;
  scorecardStatus: string | null;
}

export interface InterviewView {
  id: UUID;
  applicationId: UUID;
  candidateId: UUID;
  candidateName: string;
  openingTitle: string | null;
  roundNo: number;
  interviewType: InterviewType;
  scheduledStartAt: ISOInstant | null;
  scheduledEndAt: ISOInstant | null;
  tzName: string | null;
  locationText: string | null;
  meetingUrl: string | null;
  scorecardTemplateCode: string | null;
  scorecardDueAt: ISOInstant | null;
  rescheduledFromId: UUID | null;
  status: InterviewStatus;
  cancelReasonCode: string | null;
  completedAt: ISOInstant | null;
  proposedSlots: Slot[];
  panel: PanelView[];
}

export interface Warning {
  code: string;
  message: string;
  details?: Record<string, unknown> | null;
}

export interface InterviewOutcome {
  interview: InterviewView;
  warnings: Warning[];
}

export interface CreateInterview {
  roundNo?: number | null;
  interviewType: InterviewType;
  startAt?: ISOInstant | null;
  durationMinutes?: number | null;
  locationText?: string | null;
  meetingUrl?: string | null;
  panel: { userAccountId: UUID; panelRole: PanelRole }[];
}

export interface Rating {
  criterion: string;
  rating: number | null;
  note?: string | null;
}

export interface ScorecardView {
  id: UUID;
  interviewId: UUID;
  panelId: UUID;
  userAccountId: UUID;
  displayName: string | null;
  panelRole: PanelRole;
  ratings: Rating[];
  overallRecommendation: Recommendation | null;
  comment: string | null;
  status: 'DRAFT' | 'SUBMITTED';
  submittedAt: ISOInstant | null;
  mine: boolean;
}

/** `ScorecardService.ScorecardList`: blind until the caller has submitted (hidden ones are only counted). */
export interface ScorecardList {
  scorecards: ScorecardView[];
  hiddenCount: number;
  pending: string[];
  blind: boolean;
}

export interface ScorecardInput {
  ratings: Rating[];
  overallRecommendation: Recommendation | null;
  comment: string | null;
}

// ------------------------------------------------------------------------------------------------ assessments

export interface AssessmentView {
  id: UUID;
  applicationId: UUID;
  provider: string;
  assessmentName: string;
  inviteUrl: string | null;
  externalRef: string | null;
  dueAt: ISOInstant | null;
  score: number | null;
  maxScore: number | null;
  passMark: number | null;
  result: 'PENDING' | 'PASS' | 'FAIL' | 'INCONCLUSIVE' | null;
  resultDocumentId: UUID | null;
  expiresOn: ISODate | null;
  status: string;
  completedAt: ISOInstant | null;
  valid: boolean;
  /** When the candidate was reminded of the deadline (D-rec-dev3-08). */
  reminderSentAt?: ISOInstant | null;
}

// ------------------------------------------------------------------------------------------------ offers

/** `OfferChecks.Finding`: BLOCK stops submit and send, WARN is shown. */
export interface Finding {
  code: string;
  severity: 'BLOCK' | 'WARN';
  message: string;
  details?: Record<string, unknown> | null;
}

export interface Allowance {
  componentCode: string;
  amount: number;
  frequency?: string | null;
}

export interface OfferDraft {
  startDate: ISODate;
  employmentType?: 'FULL_TIME' | 'PART_TIME';
  contractTypeCode?: string | null;
  contractTermMonths?: number | null;
  probationDays?: number | null;
  probationPct?: number | null;
  salaryBasis: 'GROSS' | 'NET';
  baseSalaryAmount: number;
  agreedNetAmount?: number | null;
  allowances?: Allowance[];
  benefits?: string[];
  outOfBandJustification?: string | null;
  expiresOn?: ISODate | null;
  workPermitRequired?: boolean;
  /** PPL-P2C-20: the contract promised after the probation (optional). */
  postProbationContractTypeCode?: 'DEFINITE' | 'INDEFINITE' | null;
  postProbationTermMonths?: number | null;
}

/** `OfferService.OfferView`: amounts are null without `rec.offer_compensation.view` (`amountsVisible`). */
export interface OfferView {
  id: UUID;
  applicationId: UUID;
  offerVersion: number;
  previousOfferId: UUID | null;
  status: OfferStatus;
  legalEntityId: UUID;
  orgUnitId: UUID;
  gradeId: UUID | null;
  jobLevelCode: string | null;
  workLocationId: UUID | null;
  employmentType: string;
  fte: number;
  startDate: ISODate;
  contractTypeCode: string;
  contractTermMonths: number | null;
  probationDays: number | null;
  probationPct: number | null;
  salaryBasis: 'GROSS' | 'NET';
  amountsVisible: boolean;
  postProbationContractTypeCode?: 'DEFINITE' | 'INDEFINITE' | null;
  postProbationTermMonths?: number | null;
  baseSalaryAmount: number | null;
  agreedNetAmount: number | null;
  currencyCode: string;
  allowances: Allowance[];
  benefits: string[];
  compaRatio: number | null;
  outOfBand: boolean;
  outOfBandJustification: string | null;
  grossEstimate: number | null;
  netEstimate: number | null;
  employeeInsuranceEstimate: number | null;
  pitEstimate: number | null;
  employerCostEstimate: number | null;
  simLegalPackId: UUID | null;
  simOverrideVersion: number | null;
  simEffectiveDate: ISODate | null;
  simEngineVersion: string | null;
  simulatedAt: ISOInstant | null;
  workPermitRequired: boolean;
  minorAtStart: boolean;
  expiresOn: ISODate | null;
  workflowInstanceId: UUID | null;
  approvedBy: UUID | null;
  approvedAt: ISOInstant | null;
  offerLetterDocumentId: UUID | null;
  sentAt: ISOInstant | null;
  respondedAt: ISOInstant | null;
  declineReasonCode: string | null;
  responseComment: string | null;
  findings: Finding[];
  /** D-rec-dev3-02: PORTAL (the candidate answered through the portal) or RECRUITER (recorded on their behalf). */
  responseChannel?: 'PORTAL' | 'RECRUITER' | null;
  responsePortalLinkId?: UUID | null;
  /** D-rec-r2-dev3-01: when the accepted offer was reneged; null before, and for offers reneged before round 3. */
  renegedAt?: ISOInstant | null;
}

// ------------------------------------------------------------------------------------------------ reports

export interface OfferAnalytics {
  from: ISODate;
  to: ISODate;
  sent: number;
  byStatus: Record<string, number>;
  /** D-rec-dev3-17: applications whose last offer outcome in the period is ACCEPTED, RENEGED, DECLINED or EXPIRED. */
  applicationsDecided: number;
  /** Of those, ACCEPTED or RENEGED. */
  applicationsAccepted: number;
  applicationsReneged: number;
  /** (ACCEPTED + RENEGED) / decided applications. */
  acceptanceRate: number | null;
  /** RENEGED / (ACCEPTED + RENEGED). */
  renegedRate: number | null;
  outcomesByApplication: Record<string, number>;
  declineReasons: Record<string, number>;
  compaRatio: Record<string, number>;
  outOfBand: number;
  outOfBandShare: number | null;
  gross: number;
  net: number;
  netShare: number | null;
}

export interface InterviewerRow {
  userAccountId: UUID;
  name: string;
  interviews: number;
  submitted: number;
  onTime: number;
  late: number;
  missing: number;
  slaCompliance: number | null;
}

export interface InterviewerActivity {
  from: ISODate;
  to: ISODate;
  interviews: number;
  scorecardsExpected: number;
  onTime: number;
  slaCompliance: number | null;
  interviewers: InterviewerRow[];
}

export interface Period {
  from?: ISODate;
  to?: ISODate;
}

// ------------------------------------------------------------------------------------------------ endpoints

export const selectionApi = {
  interviews: (applicationId: UUID) => http.get<InterviewView[]>(`${BASE}/applications/${applicationId}/interviews`),
  createInterview: (applicationId: UUID, body: CreateInterview) =>
    http.post<InterviewOutcome>(`${BASE}/applications/${applicationId}/interviews`, body),
  cancelInterview: (id: UUID, reasonCode: string) =>
    http.post<InterviewView>(`${BASE}/interviews/${id}/cancel`, { reasonCode }),
  completeInterview: (id: UUID) => http.post<InterviewView>(`${BASE}/interviews/${id}/complete`),
  scorecards: (interviewId: UUID) => http.get<ScorecardList>(`${BASE}/interviews/${interviewId}/scorecards`),

  myInterviews: () => http.get<InterviewView[]>(`${BASE}/my/interviews`),
  myInterview: (id: UUID) => http.get<InterviewView>(`${BASE}/my/interviews/${id}`),
  myScorecards: (id: UUID) => http.get<ScorecardList>(`${BASE}/my/interviews/${id}/scorecards`),
  saveScorecard: (id: UUID, body: ScorecardInput) => http.put<ScorecardView>(`${BASE}/my/interviews/${id}/scorecard`, body),
  submitScorecard: (id: UUID, body: ScorecardInput) =>
    http.post<ScorecardView>(`${BASE}/my/interviews/${id}/scorecard/submit`, body),
  respondInvitation: (id: UUID, response: string) =>
    http.post<InterviewView>(`${BASE}/interviews/${id}/response`, { response }),

  assessments: (applicationId: UUID) => http.get<AssessmentView[]>(`${BASE}/applications/${applicationId}/assessments`),

  offers: (applicationId: UUID) => http.get<OfferView[]>(`${BASE}/applications/${applicationId}/offers`),
  createOffer: (applicationId: UUID, body: OfferDraft) =>
    http.post<OfferView>(`${BASE}/applications/${applicationId}/offers`, body),
  offer: (id: UUID) => http.get<OfferView>(`${BASE}/offers/${id}`),
  updateOffer: (id: UUID, body: OfferDraft) => http.put<OfferView>(`${BASE}/offers/${id}`, body),
  offerAction: (id: UUID, action: 'simulate' | 'submit' | 'letter' | 'send' | 'withdraw') =>
    http.post<OfferView>(`${BASE}/offers/${id}/${action}`),
  respondOffer: (id: UUID, body: { response: OfferResponse; declineReasonCode?: string | null; comment?: string | null }) =>
    http.post<OfferView>(`${BASE}/offers/${id}/response`, body),
  renegeOffer: (id: UUID, reasonCode: string) => http.post<OfferView>(`${BASE}/offers/${id}/renege`, { reasonCode }),
  /** Candidate-portal links (`/candidate-portal#<link>`, D-rec-dev3-02): OFFER to answer a SENT offer, INTERVIEW to pick a slot. */
  offerPortalLink: (id: UUID) => http.post<{ link: string }>(`${BASE}/offers/${id}/portal-link`),
  interviewPortalLink: (id: UUID) => http.post<{ link: string }>(`${BASE}/interviews/${id}/portal-link`),

  offerAnalytics: (p: Period) => http.get<OfferAnalytics>(`${BASE}/reports/offer-analytics`, { params: { ...p } }),
  interviewerActivity: (p: Period) =>
    http.get<InterviewerActivity>(`${BASE}/reports/interviewer-activity`, { params: { ...p } }),
};
