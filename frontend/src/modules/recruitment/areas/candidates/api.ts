import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

// ------------------------------------------------------------------------------------------------ codes

/** `CandidateService.SOURCES`. */
export const SOURCE_CHANNELS = [
  'CAREER_SITE', 'INTERNAL_BOARD', 'TOPCV', 'VIETNAMWORKS', 'ITVIEC', 'LINKEDIN', 'FACEBOOK', 'EMAIL_INBOX', 'AGENCY',
  'REFERRAL', 'MANUAL', 'TALENT_POOL', 'OTHER',
] as const;

/** `PipelineTemplateService.STAGE_TYPES` in funnel order; the last three are terminal. */
export const STAGE_TYPES = [
  'NEW', 'SCREENING', 'ASSESSMENT', 'INTERVIEW', 'OFFER', 'PREBOARDING', 'HIRED', 'REJECTED', 'WITHDRAWN',
] as const;
export type StageType = (typeof STAGE_TYPES)[number];
/** Stage types reached only through their dedicated action (reject / withdraw) or Dev3/Dev4 steps. */
export const TERMINAL_STAGE_TYPES: string[] = ['HIRED', 'REJECTED', 'WITHDRAWN'];

/** `CandidateMessageService.PURPOSES`. */
export const MESSAGE_PURPOSES = ['ACKNOWLEDGEMENT', 'INVITATION', 'REJECTION', 'OFFER', 'GENERAL'] as const;
/**
 * `CandidateMessageService.AUTOMATIC_CODES`: template codes the system sends on its own (D-rec-int-04).
 * `INTERVIEW_SLOTS_PROPOSED` invites the candidate to pick a slot (`{{portalLink}}`), `INTERVIEW_SCHEDULED` confirms a
 * fixed slot (D-rec-r2-dev3-06).
 */
export const AUTOMATIC_MESSAGE_CODES = [
  'INTERVIEW_SLOTS_PROPOSED', 'INTERVIEW_SCHEDULED', 'INTERVIEW_RESCHEDULED', 'INTERVIEW_CANCELLED',
  'INTERVIEW_REMINDER', 'ASSESSMENT_ASSIGNED', 'ASSESSMENT_REMINDER', 'OFFER_SENT',
] as const;
/** Placeholders a template may use (`{{name}}`). */
export const MESSAGE_PLACEHOLDERS = ['candidateName', 'openingTitle', 'stageName', 'dueAt', 'portalLink'] as const;

/** `CandidateFileService.FILE_TYPES` without the sensitive ones (those need `rec.candidate.view_sensitive`). */
export const FILE_TYPES = ['CV', 'COVER_LETTER', 'DEGREE', 'CERTIFICATE', 'PHOTO', 'OFFER_LETTER', 'OTHER'];
export const SENSITIVE_FILE_TYPES = ['HEALTH_CERT', 'JUDICIAL_RECORD', 'ID_SCAN'];

export type ReasonKind = 'REJECTION' | 'WITHDRAWAL';

// ------------------------------------------------------------------------------------------------ candidates

export interface SearchHit {
  id: UUID;
  fullName: string;
  emailMasked?: string | null;
  phoneMasked?: string | null;
  skills: string[];
  tags: string[];
  sourceChannel?: string | null;
  status: string;
  applicationCount: number;
  lastAppliedAt?: ISOInstant | null;
}

export interface SearchPage {
  items: SearchHit[];
  hasMore: boolean;
}

export interface CandidateSearch {
  q?: string;
  skills?: string[];
  tags?: string[];
  source?: string;
  status?: string;
  openingId?: UUID;
  stageType?: string;
  talentPoolId?: UUID;
  limit?: number;
  offset?: number;
}

export interface CandidateView {
  id: UUID;
  familyName?: string | null;
  middleName?: string | null;
  givenName?: string | null;
  fullName: string;
  birthDate?: ISODate | null;
  genderCode?: string | null;
  nationalityCode?: string | null;
  emailMasked?: string | null;
  phoneMasked?: string | null;
  hasAddress: boolean;
  idDocType?: string | null;
  idDocMasked?: string | null;
  profile?: Record<string, unknown> | null;
  skills: string[];
  tags: string[];
  expectedSalaryAmount?: number | null;
  expectedSalaryBasis?: string | null;
  currencyCode?: string | null;
  compensationMasked: boolean;
  noticePeriodDays?: number | null;
  sourceChannel?: string | null;
  employeePersonId?: UUID | null;
  employeeEmploymentId?: UUID | null;
  rehireIneligible: boolean;
  mergedIntoId?: UUID | null;
  status: string;
  createdAt: ISOInstant;
  version: number;
}

/** `CandidateController.CandidateRequest`. */
export interface CandidateInput {
  fullName?: string | null;
  familyName?: string | null;
  middleName?: string | null;
  givenName?: string | null;
  birthDate?: ISODate | null;
  genderCode?: string | null;
  nationalityCode?: string | null;
  email?: string | null;
  phone?: string | null;
  address?: string | null;
  skills?: string[];
  tags?: string[];
  expectedSalaryAmount?: number | null;
  expectedSalaryBasis?: string | null;
  noticePeriodDays?: number | null;
  sourceChannel?: string | null;
  version?: number;
}

export interface DuplicateView {
  kind: 'CANDIDATE' | 'EMPLOYEE' | string;
  candidateId?: UUID | null;
  fullName?: string | null;
  status?: string | null;
  personId?: UUID | null;
  employmentId?: UUID | null;
  employmentStatus?: string | null;
  rehireIneligible: boolean;
  matchedOn: string[];
}

export interface CreateResult {
  candidate: CandidateView;
  possibleDuplicates: DuplicateView[];
}

export interface ContactView {
  candidateId: UUID;
  email?: string | null;
  phone?: string | null;
  address?: string | null;
  idDocType?: string | null;
  idDocNumber?: string | null;
}

export interface FileView {
  id: UUID;
  fileType: string;
  documentId: UUID;
  fileName: string;
  mediaType?: string | null;
  sizeBytes?: number | null;
  scanStatus?: string | null;
  sensitive: boolean;
  parseStatus?: string | null;
  parseConfidence?: number | null;
  uploadedAt: ISOInstant;
  version: number;
}

/** `CvParser.ParsedCv`: the stub parser's proposal; nothing reaches the profile until the recruiter confirms. */
export interface ParsedCv {
  status: string;
  failureCode?: string | null;
  fullName?: string | null;
  email?: string | null;
  phone?: string | null;
  birthDate?: ISODate | null;
  skills?: string[] | null;
  languages?: string[] | null;
  confidence?: Record<string, number> | null;
  overallConfidence?: number | null;
}

export interface ParseProposal {
  fileId: UUID;
  parser: string;
  parsed: ParsedCv;
}

export interface MergeView {
  id: UUID;
  survivorId: UUID;
  mergedId: UUID;
  movedApplicationIds: UUID[];
  matchReasons: string[];
  mergedAt: ISOInstant;
  revertedAt?: ISOInstant | null;
}

// ------------------------------------------------------------------------------------------------ applications

export interface StageRef {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  stageType: string;
}

export interface ApplicationView {
  id: UUID;
  candidateId: UUID;
  candidateName: string;
  openingId: UUID;
  openingCode?: string | null;
  openingTitle?: string | null;
  sourceChannel?: string | null;
  status: string;
  stage: StageRef;
  knockoutFlag: boolean;
  rejectionReasonCode?: string | null;
  withdrawalReasonCode?: string | null;
  internal: boolean;
  appliedAt: ISOInstant;
  closedAt?: ISOInstant | null;
  hiredAt?: ISOInstant | null;
  version: number;
}

export interface ApplicationPage {
  items: ApplicationView[];
  hasMore: boolean;
}

export interface ApplicationQuery {
  openingId?: UUID;
  candidateId?: UUID;
  stageId?: UUID;
  status?: string;
  knockout?: boolean;
  source?: string;
  limit?: number;
  offset?: number;
}

export interface HistoryEntry {
  id: UUID;
  fromStage?: StageRef | null;
  toStage?: StageRef | null;
  fromStatus?: string | null;
  toStatus?: string | null;
  reasonCode?: string | null;
  changedBy?: UUID | null;
  changedAt: ISOInstant;
  bulk: boolean;
  secondsInStage?: number | null;
}

export type BulkAction = 'MOVE' | 'REJECT' | 'WITHDRAW';

export interface BulkResult {
  succeeded: number;
  failed: number;
  items: { applicationId: UUID; ok: boolean; errorCode?: string | null; message?: string | null }[];
}

// ------------------------------------------------------------------------------------------------ pipeline config

export interface StageView {
  id: UUID;
  templateId?: UUID | null;
  jobOpeningId?: UUID | null;
  seq: number;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  stageType: string;
  active: boolean;
  version: number;
}

export interface PipelineTemplate {
  id: UUID;
  code: string;
  name: string;
  isDefault: boolean;
  status: string;
  version: number;
  stages: StageView[];
}

export interface StageInput {
  code: string;
  nameVi: string;
  nameEn?: string | null;
  stageType: string;
  seq?: number | null;
}

export interface ReasonCode {
  id?: UUID | null;
  kind: ReasonKind;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  active: boolean;
  sortOrder: number;
  builtIn: boolean;
  version: number;
}

// ------------------------------------------------------------------------------------------------ communications

export interface MessageTemplate {
  id?: UUID | null;
  code: string;
  purpose: string;
  channel: string;
  subjectVi?: string | null;
  bodyVi: string;
  subjectEn?: string | null;
  bodyEn?: string | null;
  active: boolean;
  builtIn: boolean;
  version: number;
}

export interface MessageTemplateInput {
  code: string;
  purpose: string;
  channel?: string;
  subjectVi?: string | null;
  bodyVi: string;
  subjectEn?: string | null;
  bodyEn?: string | null;
  active?: boolean;
  version?: number | null;
}

export interface MessageView {
  id: UUID;
  candidateId: UUID;
  applicationId?: UUID | null;
  templateCode: string;
  purpose: string;
  channel: string;
  locale: string;
  status: string;
  failureCode?: string | null;
  bulk: boolean;
  sentAt: ISOInstant;
}

export interface TimelineEntry {
  kind: 'STAGE' | 'MESSAGE' | 'FILE' | string;
  at: ISOInstant;
  refId: UUID;
  applicationId?: UUID | null;
  openingTitle?: string | null;
  detail?: string | null;
  status?: string | null;
  reasonCode?: string | null;
  actor?: UUID | null;
}

export interface BulkMessageItem {
  applicationId: UUID;
  ok: boolean;
  status?: string | null;
  errorCode?: string | null;
}

// ------------------------------------------------------------------------------------------------ talent pools

export interface TalentPool {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  description?: string | null;
  status: string;
  memberCount: number;
  version: number;
}

export interface PoolMember {
  id: UUID;
  candidateId: UUID;
  fullName: string;
  skills: string[];
  candidateTags: string[];
  tags: string[];
  nationalityCode?: string | null;
  lastStageType?: string | null;
  addedAt: ISOInstant;
  consentValid: boolean;
}

// ------------------------------------------------------------------------------------------------ reports

export interface ReportFilter {
  openingId?: UUID;
  from?: ISODate;
  to?: ISODate;
}

export interface Funnel {
  applications: number;
  stages: { stageType: string; reached: number; conversionPct?: number | null }[];
  bySource: { sourceChannel: string; applications: number; hired: number; hireRatePct?: number | null }[];
}

export interface TimeToFill {
  hires: number;
  avgDaysToHire?: number | null;
  medianDaysToHire?: number | null;
  avgDaysToFill?: number | null;
  medianDaysToFill?: number | null;
  timeInStage: { stageType: string; transitions: number; avgHours?: number | null }[];
}

export interface RejectionRow {
  openingId: UUID;
  openingCode?: string | null;
  fromStageType?: string | null;
  reasonCode: string;
  count: number;
}

// ------------------------------------------------------------------------------------------------ client

const BASE = '/recruitment';

export const candidatesApi = {
  search: (q: CandidateSearch) => http.get<SearchPage>(`${BASE}/candidates`, { params: { ...q } }),
  create: (body: CandidateInput) => http.post<CreateResult>(`${BASE}/candidates`, body),
  get: (id: UUID) => http.get<CandidateView>(`${BASE}/candidates/${id}`),
  update: (id: UUID, body: CandidateInput) => http.put<CandidateView>(`${BASE}/candidates/${id}`, body),
  /** Plain P3 contact data; audited on the server (READ_SENSITIVE). */
  contact: (id: UUID) => http.get<ContactView>(`${BASE}/candidates/${id}/contact`),
  duplicates: (id: UUID) =>
    http.get<{ matches: DuplicateView[]; employeeCheckAvailable: boolean }>(`${BASE}/candidates/${id}/duplicates`),
  files: (id: UUID) => http.get<FileView[]>(`${BASE}/candidates/${id}/files`),
  upload: (id: UUID, file: File, fileType = 'CV') => {
    const form = new FormData();
    form.append('file', file);
    return http.post<FileView>(`${BASE}/candidates/${id}/files`, form, { params: { fileType } });
  },
  download: (id: UUID, fileId: UUID) =>
    http.get<{ url: string; expiresAt: ISOInstant; fileName: string }>(`${BASE}/candidates/${id}/files/${fileId}/download`),
  /** The parse proposal (contains contacts: audited on the server). */
  parsed: (id: UUID, fileId: UUID) => http.get<ParseProposal>(`${BASE}/candidates/${id}/files/${fileId}/parsed`),
  /** Applies the confirmed fields (null = keep) and marks the file CONFIRMED (BR-REC-022). */
  confirmParsed: (id: UUID, fileId: UUID, fields: CandidateInput, candidateVersion: number) =>
    http.post<CandidateView>(`${BASE}/candidates/${id}/files/${fileId}/confirm`, { fields, candidateVersion }),
  merge: (survivorId: UUID, mergedId: UUID) => http.post<MergeView>(`${BASE}/candidates/${survivorId}/merge`, { mergedId }),
  merges: (id: UUID) => http.get<MergeView[]>(`${BASE}/candidates/${id}/merges`),
  revertMerge: (mergeId: UUID) => http.post<MergeView>(`${BASE}/candidates/merges/${mergeId}/revert`),
  messages: (id: UUID) => http.get<MessageView[]>(`${BASE}/candidates/${id}/messages`),
  send: (id: UUID, body: { templateCode: string; applicationId?: UUID | null; locale?: string | null }) =>
    http.post<MessageView>(`${BASE}/candidates/${id}/messages`, body),
  timeline: (id: UUID) => http.get<TimelineEntry[]>(`${BASE}/candidates/${id}/timeline`),
};

/** POST /applications (recruiter adds an application to an opening; `ApplicationController.IntakeBody`). */
export interface IntakeBody {
  openingId: UUID;
  candidateId?: UUID | null;
  candidate?: CandidateInput | null;
  sourceChannel?: string;
  internalEmploymentId?: UUID | null;
  /** Screening answers by question code (`ScreeningRules`; r6-dev1-03): advisory, a knock-out only flags. */
  screeningAnswers?: Record<string, unknown> | null;
}

/** `OpeningService.ScreeningQuestion` as the recruiter sees it (with the knock-out answer). */
export interface OpeningQuestion {
  code: string;
  type: 'YES_NO' | 'CHOICE' | 'NUMBER' | 'TEXT' | string;
  textVi: string;
  textEn?: string | null;
  options?: string[] | null;
  knockoutAnswer?: unknown;
  required?: boolean;
}

/**
 * `ApplicationIntake.IntakeResult`. `candidateReused` (D-rec-r5-dev1-03): the backend found an existing profile itself
 * (the employee's internal candidate or the same e-mail) and the details entered were not written to it. An explicit
 * `candidateId` is never reported as re-used (D-rec-r6-dev1-01).
 */
export interface IntakeResult {
  candidateId: UUID;
  candidateCreated: boolean;
  candidateReused: boolean;
  applicationId: UUID;
  stageId: UUID;
  knockoutFlag: boolean;
  knockoutCodes: string[];
  possibleDuplicates: DuplicateView[];
}

/** People `EmployeeDirectoryService.EmployeeRow` (GET /people/employees), for picking an internal applicant. */
export interface EmployeeLookup {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
}

export const employeeLookupApi = {
  search: (q?: string) =>
    http.get<{ items: EmployeeLookup[] }>('/people/employees', { params: { q: q || undefined, size: 20 } }),
};

export const applicationsApi = {
  /** The screening questions of an opening (GET /openings/{id}), for the add-application drawer. */
  openingQuestions: (openingId: UUID) =>
    http.get<{ screeningQuestions?: OpeningQuestion[] | null }>(`${BASE}/openings/${openingId}`).then((o) => o.screeningQuestions ?? []),
  list: (q: ApplicationQuery) => http.get<ApplicationPage>(`${BASE}/applications`, { params: { ...q } }),
  get: (id: UUID) => http.get<ApplicationView>(`${BASE}/applications/${id}`),
  history: (id: UUID) => http.get<HistoryEntry[]>(`${BASE}/applications/${id}/history`),
  intake: (body: IntakeBody) => http.post<IntakeResult>(`${BASE}/applications`, body),
  move: (id: UUID, stageId: UUID, version?: number) =>
    http.post<ApplicationView>(`${BASE}/applications/${id}/move`, { stageId, version }),
  reject: (id: UUID, reasonCode: string, version?: number) =>
    http.post<ApplicationView>(`${BASE}/applications/${id}/reject`, { reasonCode, version }),
  withdraw: (id: UUID, reasonCode: string, version?: number) =>
    http.post<ApplicationView>(`${BASE}/applications/${id}/withdraw`, { reasonCode, version }),
  hold: (id: UUID, onHold: boolean, version?: number) =>
    http.post<ApplicationView>(`${BASE}/applications/${id}/hold`, { onHold, version }),
  bulk: (body: { action: BulkAction; applicationIds: UUID[]; stageId?: UUID; reasonCode?: string }) =>
    http.post<BulkResult>(`${BASE}/applications/bulk`, body),
  bulkMessage: (body: { templateCode: string; applicationIds: UUID[]; locale?: string | null }) =>
    http.post<BulkMessageItem[]>(`${BASE}/applications/bulk-message`, body),
};

/** Hiring managers and interviewers: only the applications they are assigned to (BR-REC-032). */
export const assignedApi = {
  list: (q: { openingId?: UUID; status?: string; limit?: number; offset?: number }) =>
    http.get<ApplicationPage>(`${BASE}/assigned/applications`, { params: { ...q } }),
  get: (id: UUID) => http.get<ApplicationView>(`${BASE}/assigned/applications/${id}`),
  history: (id: UUID) => http.get<HistoryEntry[]>(`${BASE}/assigned/applications/${id}/history`),
};

export const pipelineApi = {
  templates: () => http.get<PipelineTemplate[]>(`${BASE}/pipeline-templates`),
  createTemplate: (body: { code: string; name: string; isDefault?: boolean; stages: StageInput[] }) =>
    http.post<PipelineTemplate>(`${BASE}/pipeline-templates`, body),
  addStage: (templateId: UUID, body: StageInput) =>
    http.post<StageView>(`${BASE}/pipeline-templates/${templateId}/stages`, body),
  updateStage: (stageId: UUID, body: { nameVi?: string; nameEn?: string; seq?: number; active?: boolean; version: number }) =>
    http.put<StageView>(`${BASE}/pipeline-stages/${stageId}`, body),
  openingPipeline: (openingId: UUID) => http.get<StageView[]>(`${BASE}/openings/${openingId}/pipeline`),
  addOpeningStage: (openingId: UUID, body: StageInput) =>
    http.post<StageView>(`${BASE}/openings/${openingId}/stages`, body),
  reasons: (kind: ReasonKind) => http.get<ReasonCode[]>(`${BASE}/reason-codes`, { params: { kind } }),
  saveReason: (body: Omit<ReasonCode, 'id' | 'builtIn' | 'version'> & { version?: number | null }) =>
    http.put<ReasonCode>(`${BASE}/reason-codes`, body),
  messageTemplates: () => http.get<MessageTemplate[]>(`${BASE}/message-templates`),
  saveMessageTemplate: (body: MessageTemplateInput) => http.put<MessageTemplate>(`${BASE}/message-templates`, body),
};

export const talentPoolsApi = {
  list: () => http.get<TalentPool[]>(`${BASE}/talent-pools`),
  create: (body: { code: string; nameVi: string; nameEn?: string | null; description?: string | null }) =>
    http.post<TalentPool>(`${BASE}/talent-pools`, body),
  members: (id: UUID, includeLapsed = false) =>
    http.get<PoolMember[]>(`${BASE}/talent-pools/${id}/members`, { params: { includeLapsed } }),
  addMember: (id: UUID, candidateId: UUID, tags: string[] = []) =>
    http.post<PoolMember>(`${BASE}/talent-pools/${id}/members`, { candidateId, tags }),
  removeMember: (id: UUID, candidateId: UUID) => http.delete(`${BASE}/talent-pools/${id}/members/${candidateId}`),
};

export const reportsApi = {
  funnel: (f: ReportFilter) => http.get<Funnel>(`${BASE}/reports/funnel`, { params: { ...f } }),
  timeToFill: (f: ReportFilter) => http.get<TimeToFill>(`${BASE}/reports/time-to-fill`, { params: { ...f } }),
  rejections: (f: ReportFilter) => http.get<RejectionRow[]>(`${BASE}/reports/rejection-reasons`, { params: { ...f } }),
};
