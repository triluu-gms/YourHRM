import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import type { ChecklistView } from '../checklists/api';
import type { SeparationStatus } from './api';

// ------------------------------------------------------------------------------------------ offboarding (BR-PPL-062)

/** `OffboardingService.ASSET_CATEGORIES`. */
export const ASSET_CATEGORIES = ['IT_EQUIPMENT', 'ACCESS_CARD', 'KEY', 'UNIFORM', 'VEHICLE', 'DOCUMENT', 'TOOL', 'OTHER'] as const;
export type AssetCategory = (typeof ASSET_CATEGORIES)[number];
/** `OffboardingService.ASSET_STATUSES`; WAIVED needs a note. */
export const ASSET_STATUSES = ['PENDING', 'RETURNED', 'LOST', 'DAMAGED', 'WAIVED'] as const;
export type AssetStatus = (typeof ASSET_STATUSES)[number];
/** `OffboardingService.EXIT_REASONS`. */
export const EXIT_REASONS = [
  'COMPENSATION',
  'CAREER',
  'MANAGER',
  'WORKLOAD',
  'WORK_ENVIRONMENT',
  'RELOCATION',
  'PERSONAL',
  'HEALTH',
  'STUDY',
  'OTHER',
] as const;
export type ExitReason = (typeof EXIT_REASONS)[number];
/** `OffboardingService.EXIT_QUESTIONS` (free answers, ≤ 4000 characters each). */
export const EXIT_QUESTIONS = ['REASON_DETAIL', 'WHAT_WENT_WELL', 'WHAT_TO_IMPROVE', 'MANAGER_FEEDBACK', 'OTHER_COMMENTS'] as const;
export type ExitQuestion = (typeof EXIT_QUESTIONS)[number];

/** Offboarding applies to an approved separation only (`LeaverFacts.Leaver.live`). */
export const offboardingApplies = (s: SeparationStatus) => s === 'APPROVED' || s === 'SCHEDULED' || s === 'COMPLETED';

/** `OffboardingService.AssetRequest`; on update `version` is required and null fields keep their value. */
export interface AssetRequest {
  assetCategory?: AssetCategory | null;
  assetName?: string | null;
  assetTag?: string | null;
  quantity?: number | null;
  ownerRoleCode?: string | null;
  returnDueDate?: ISODate | null;
  status?: AssetStatus | null;
  returnedOn?: ISODate | null;
  conditionNote?: string | null;
  valueAmount?: number | null;
  version?: number | null;
}

/** `OffboardingService.AssetView`. */
export interface AssetView {
  id: UUID;
  assetCategory: AssetCategory;
  assetName: string;
  assetTag?: string | null;
  quantity: number;
  ownerRoleCode?: string | null;
  returnDueDate?: ISODate | null;
  status: AssetStatus;
  returnedOn?: ISODate | null;
  conditionNote?: string | null;
  valueAmount?: number | null;
  currencyCode?: string | null;
  /** Material-liability case opened for a lost / damaged asset (BR-PPL-083). */
  liabilityId?: UUID | null;
  version: number;
}

/** `OffboardingService.HandoverRequest` (`version` from the second save on). */
export interface HandoverRequest {
  receiverEmploymentId?: UUID | null;
  handoverDate?: ISODate | null;
  workItems?: string | null;
  notes?: string | null;
  version?: number | null;
}

/** `OffboardingService.HandoverView`; SIGNED = the signed minutes are uploaded and the hand-over is frozen. */
export interface HandoverView {
  id: UUID;
  receiverEmploymentId?: UUID | null;
  receiverName?: string | null;
  handoverDate?: ISODate | null;
  workItems?: string | null;
  notes?: string | null;
  documentId?: UUID | null;
  status: 'DRAFT' | 'SIGNED' | string;
  signedAt?: ISOInstant | null;
  version: number;
}

/** `OffboardingService.ExitInterviewRequest`. */
export interface ExitInterviewRequest {
  reasonCategory?: ExitReason | null;
  wouldRejoin?: boolean | null;
  /** 1–5. */
  satisfactionScore?: number | null;
  answers?: Partial<Record<ExitQuestion, string>>;
  declined?: boolean | null;
}

/** `OffboardingService.ExitInterviewView`; answers only with hr.exit_interview.view (audited) or for the leaver. */
export interface ExitInterviewView {
  id: UUID;
  status: 'INVITED' | 'COMPLETED' | 'DECLINED' | string;
  channel?: 'ESS' | 'INTERVIEW' | string | null;
  reasonCategory?: ExitReason | null;
  wouldRejoin?: boolean | null;
  satisfactionScore?: number | null;
  answers: Partial<Record<ExitQuestion, string>>;
  answersHidden: boolean;
  submittedAt?: ISOInstant | null;
  version: number;
}

/** `OffboardingService.Overview`; `ready` = checklist closed, no asset pending and the minutes signed. */
export interface OffboardingOverview {
  separationId: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  separationType?: string | null;
  separationStatus: SeparationStatus;
  lastWorkingDate?: ISODate | null;
  terminationDate?: ISODate | null;
  accessRevocationDate?: ISODate | null;
  checklist?: ChecklistView | null;
  clearanceOpen: number;
  assets: AssetView[];
  assetsOutstanding: number;
  handover?: HandoverView | null;
  exitInterview?: ExitInterviewView | null;
  ready: boolean;
}

// ---------------------------------------------------------------------------------- post-separation (BR-PPL-076)

/** `ObligationRules` built-ins; tenants add their own codes. */
export const BUILTIN_OBLIGATIONS = ['SI_BOOK_RETURN', 'ORIGINAL_DOCS_RETURN', 'WORK_CONFIRMATION', 'PIT_WITHHOLDING_CERT'] as const;
export type ObligationStatus = 'AWAITING_REQUEST' | 'OPEN' | 'DONE' | 'WAIVED' | 'CANCELLED';

/** `PostSeparationService.ObligationView`; `anchor` TERMINATION or REQUEST; no `dueDate` = legal parameter missing. */
export interface ObligationView {
  id: UUID;
  obligationCode: string;
  title?: string | null;
  anchor?: 'TERMINATION' | 'REQUEST' | string | null;
  requestedOn?: ISODate | null;
  dueDate?: ISODate | null;
  status: ObligationStatus;
  doneOn?: ISODate | null;
  documentId?: UUID | null;
  note?: string | null;
  overdue: boolean;
  version: number;
}

/** `PostSeparationService.Overview`. */
export interface PostSeparationOverview {
  separationId: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  terminationDate?: ISODate | null;
  separationStatus: SeparationStatus;
  rehireEligible?: boolean | null;
  /** The former employee's read-only ESS window (termination + core.former_employee_access_days). */
  essReadOnlyUntil?: ISODate | null;
  siBookCustody?: string | null;
  obligations: ObligationView[];
}

/** `PostSeparationService.OpenObligation` (HR work list row). */
export interface OpenObligation {
  separationId: UUID;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  terminationDate?: ISODate | null;
  obligation: ObligationView;
}

export interface NewObligationRequest {
  code: string;
  title: string;
  dueDate?: ISODate | null;
}

/** `Documents.DocumentView` (the parts the UI uses). */
export interface UploadedDocument {
  id: UUID;
  fileName?: string | null;
}

const S = (id: UUID) => `/people/separations/${id}`;
const O = '/people/post-separation/obligations';

export const offboardingApi = {
  overview: (separationId: UUID) => http.get<OffboardingOverview>(`${S(separationId)}/offboarding`),
  addAsset: (separationId: UUID, body: AssetRequest) => http.post<AssetView>(`${S(separationId)}/offboarding/assets`, body),
  updateAsset: (separationId: UUID, assetId: UUID, body: AssetRequest) =>
    http.put<AssetView>(`${S(separationId)}/offboarding/assets/${assetId}`, body),
  saveHandover: (separationId: UUID, body: HandoverRequest) => http.put<HandoverView>(`${S(separationId)}/offboarding/handover`, body),
  signHandover: (separationId: UUID, form: FormData) => http.post<HandoverView>(`${S(separationId)}/offboarding/handover/signed`, form),
  recordExitInterview: (separationId: UUID, body: ExitInterviewRequest) =>
    http.post<ExitInterviewView>(`${S(separationId)}/offboarding/exit-interview`, body),
  inviteExitInterview: (separationId: UUID) => http.post<OffboardingOverview>(`${S(separationId)}/offboarding/exit-interview/invite`, {}),

  /** ESS: the leaver's own survey, or null when not invited (204). */
  myExitInterview: async () => (await http.get<ExitInterviewView | undefined>('/people/me/exit-interview')) ?? null,
  submitMyExitInterview: (body: ExitInterviewRequest) => http.post<ExitInterviewView>('/people/me/exit-interview', body),
};

export const postSeparationApi = {
  openList: (overdueOnly: boolean) => http.get<OpenObligation[]>(O, { params: { overdueOnly } }),
  overview: (separationId: UUID) => http.get<PostSeparationOverview>(`${S(separationId)}/post-separation`),
  add: (separationId: UUID, body: NewObligationRequest) => http.post<ObligationView>(`${S(separationId)}/post-separation/obligations`, body),
  setRehire: (separationId: UUID, eligible: boolean) =>
    http.post<PostSeparationOverview>(`${S(separationId)}/post-separation/rehire-eligibility`, { eligible }),
  request: (id: UUID, version: number, requestedOn?: ISODate | null) =>
    http.post<ObligationView>(`${O}/${id}/request`, { requestedOn: requestedOn ?? null, version }),
  complete: (id: UUID, body: { doneOn?: ISODate | null; documentId?: UUID | null; note?: string | null; version: number }) =>
    http.post<ObligationView>(`${O}/${id}/complete`, body),
  waive: (id: UUID, version: number, note: string) => http.post<ObligationView>(`${O}/${id}/waive`, { note, version }),
  upload: (id: UUID, form: FormData) => http.post<UploadedDocument>(`${O}/${id}/documents`, form),
};
