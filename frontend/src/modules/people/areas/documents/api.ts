import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { fileForm } from '../../common';

/**
 * Employee document repository, legal hold, retention purge (BR-PPL-133/154, NFR-PPL-012), e-signature
 * (BR-PPL-058/134), HR letters (BR-PPL-132) and the People view over Core document templates (BR-PPL-131).
 */

/** Core template permissions (`CorePermissions`); People does not import the Core module. */
export const CORE_TEMPLATE_VIEW = 'core.document_template.view';
export const CORE_TEMPLATE_MANAGE = 'core.document_template.manage';

export const CONFIDENTIALITIES = ['INTERNAL', 'CONFIDENTIAL', 'RESTRICTED'] as const;
export const RETENTION_ANCHORS = ['EMPLOYMENT_END', 'UPLOAD'] as const;
export const LETTER_TYPES = ['EMPLOYMENT_CONFIRMATION', 'INCOME_CONFIRMATION', 'VISA_SUPPORT', 'WORK_EXPERIENCE'] as const;
export type LetterType = (typeof LETTER_TYPES)[number];
export const LETTER_STATUSES = ['PENDING_APPROVAL', 'ISSUED', 'REJECTED', 'CANCELLED', 'FAILED'] as const;
/** Envelope states the employer can still act on (refresh / cancel). */
export const OPEN_ENVELOPE_STATUSES = ['DRAFT', 'SENT', 'EMPLOYEE_SIGNED', 'EMPLOYER_SIGNED'];

/** `EmployeeDocumentService.CategoryView`. */
export interface CategoryView {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  retentionYears?: number | null;
  /** Category years raised to the legal floor when statutory; null = kept until the legal floor is known. */
  effectiveRetentionYears?: number | null;
  retentionAnchor: string;
  statutory: boolean;
  confidentiality: string;
  essVisible: boolean;
  retentionClassCode?: string | null;
  active: boolean;
  version: number;
}

export interface CategoryRequest {
  nameVi: string;
  nameEn?: string | null;
  retentionYears?: number | null;
  retentionAnchor: string;
  statutory: boolean;
  confidentiality: string;
  essVisible: boolean;
  retentionClassCode?: string | null;
  active: boolean;
  version?: number | null;
}

/** `EmployeeDocumentService.DocumentView`. */
export interface EmployeeDocumentView {
  id: UUID;
  personId: UUID;
  employmentId?: UUID | null;
  categoryCode: string;
  documentId?: UUID | null;
  title: string;
  confidentiality: string;
  sourceEntity?: string | null;
  sourceId?: UUID | null;
  versionNo: number;
  status: string;
  retentionAnchorDate?: ISODate | null;
  retentionUntil?: ISODate | null;
  held: boolean;
  createdAt: ISOInstant;
  version: number;
}

/** `EmployeeDocumentService.HoldView`. */
export interface HoldView {
  id: UUID;
  personId: UUID;
  categoryCode?: string | null;
  reason: string;
  caseRef?: string | null;
  status: string;
  placedAt: ISOInstant;
  releasedAt?: ISOInstant | null;
  releaseReason?: string | null;
  version: number;
}

export interface PurgeCandidate {
  hrDocumentId: UUID;
  personId: UUID;
  categoryCode: string;
  retentionUntil: ISODate;
  held: boolean;
}

export interface PersonCandidate {
  personId: UUID;
  employeeNos?: string | null;
  lastEmploymentEnd: ISODate;
  stage: 'RESTRICTED' | 'FULL';
  dueOn: ISODate;
  held: boolean;
}

export interface PurgeEntry {
  seq: number;
  target: 'DOCUMENT' | 'PERSON';
  personId: UUID;
  hrDocumentId?: UUID | null;
  documentId?: UUID | null;
  categoryCode?: string | null;
  retentionUntil?: ISODate | null;
  outcome: string;
  runRef: string;
  purgedAt: ISOInstant;
  rowHash: string;
}

export interface DocumentPurgeResult {
  runRef: string;
  purged: number;
  heldBack: number;
}

export interface PersonPurgeResult {
  runRef: string;
  restricted: number;
  full: number;
  heldBack: number;
}

export interface ChainCheck {
  entries: number;
  valid: boolean;
  firstBrokenSeq?: number | null;
}

export interface DownloadLink {
  url: string;
  expiresAt: ISOInstant;
}

/** `EContractService.EnvelopeView`. */
export interface EnvelopeView {
  id: UUID;
  subjectType: 'CONTRACT' | 'APPENDIX' | 'DECISION' | 'LETTER';
  subjectId: UUID;
  personId: UUID;
  documentId: UUID;
  signedDocumentId?: UUID | null;
  providerCode: string;
  status: string;
  signers: { role: string; name?: string; status?: string; signedAt?: string }[];
  declineReason?: string | null;
  nationalPlatformStatus: string;
  nationalPlatformRef?: string | null;
  nationalPlatformError?: string | null;
  sentAt?: ISOInstant | null;
  completedAt?: ISOInstant | null;
  expiresOn?: ISODate | null;
  version: number;
}

export interface SendForSignature {
  employerSignerName?: string | null;
  employerSignerEmail?: string | null;
  employeeEmail?: string | null;
  message?: string | null;
}

/** Path segment of the subject in `POST /people/{segment}/{id}/esign`. */
export const ESIGN_SEGMENTS = {
  CONTRACT: 'contracts',
  APPENDIX: 'contract-appendices',
  DECISION: 'decisions',
  LETTER: 'letters',
} as const;

/** `LetterService.LetterView`. */
export interface LetterView {
  id: UUID;
  personId: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  letterType: LetterType;
  language: 'VI' | 'EN';
  purpose?: string | null;
  addressee?: string | null;
  incomeMonths?: number | null;
  channel: 'ESS' | 'HR';
  status: string;
  documentId?: UUID | null;
  documentNumber?: string | null;
  decisionNote?: string | null;
  failureReason?: string | null;
  issuedAt?: ISOInstant | null;
  createdAt: ISOInstant;
  version: number;
}

export interface LetterRequest {
  employmentId?: UUID | null;
  letterType: LetterType;
  language: 'VI' | 'EN';
  purpose?: string | null;
  addressee?: string | null;
  incomeMonths?: number | null;
}

/** Core `DocumentTemplateDefinition` / `TemplateView` (subset used by People, BR-PPL-131). */
export interface TemplateDefinition {
  code: string;
  ownerModule: string;
  purpose: string;
  nameVi: string;
  nameEn?: string | null;
}

export interface TemplateVersionView {
  id: UUID;
  versionNo: number;
  sourceFormat: string;
  outputFormat: string;
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED';
  validFrom: ISODate;
  validTo?: ISODate | null;
}

export interface TemplateView {
  id: UUID;
  code: string;
  ownerModule: string;
  purpose: string;
  nameVi: string;
  nameEn?: string | null;
  legalEntityId?: UUID | null;
  status: string;
  versions: TemplateVersionView[];
}

const P = '/people';

export const documentsApi = {
  categories: () => http.get<CategoryView[]>(`${P}/document-categories`),
  saveCategory: (code: string, body: CategoryRequest) => http.put<CategoryView>(`${P}/document-categories/${code}`, body),

  list: (personId: UUID) => http.get<EmployeeDocumentView[]>(`${P}/persons/${personId}/documents`),
  upload: (personId: UUID, file: File, categoryCode: string, title?: string) =>
    http.post<EmployeeDocumentView>(`${P}/persons/${personId}/documents`, fileForm(file, { categoryCode, title })),
  addVersion: (id: UUID, version: number, file: File) =>
    http.post<EmployeeDocumentView>(`${P}/employee-documents/${id}/versions`, fileForm(file), { params: { version } }),
  withdraw: (id: UUID, version: number) => http.post<EmployeeDocumentView>(`${P}/employee-documents/${id}/withdraw`, { version }),
  link: (id: UUID) => http.get<DownloadLink>(`${P}/employee-documents/${id}/link`),
  mine: () => http.get<EmployeeDocumentView[]>(`${P}/me/employee-documents`),
  myLink: (id: UUID) => http.get<DownloadLink>(`${P}/me/employee-documents/${id}/link`),

  holds: (personId: UUID) => http.get<HoldView[]>(`${P}/persons/${personId}/legal-holds`),
  placeHold: (personId: UUID, body: { categoryCode?: string | null; reason: string; caseRef?: string | null }) =>
    http.post<HoldView>(`${P}/persons/${personId}/legal-holds`, body),
  releaseHold: (id: UUID, reason: string) => http.post<HoldView>(`${P}/legal-holds/${id}/release`, { reason }),

  documentsDue: () => http.get<PurgeCandidate[]>(`${P}/retention/documents/due`),
  purgeDocuments: () => http.post<DocumentPurgeResult>(`${P}/retention/documents/purge`),
  personsDue: () => http.get<PersonCandidate[]>(`${P}/retention/persons/due`),
  purgePersons: () => http.post<PersonPurgeResult>(`${P}/retention/persons/purge`),
  purgeLog: () => http.get<PurgeEntry[]>(`${P}/retention/purge-log`),
  verifyLog: () => http.get<ChainCheck>(`${P}/retention/purge-log/verify`),

  esignCapabilities: () => http.get<{ available: boolean }>(`${P}/esign/capabilities`),
  sendForSignature: (subjectType: keyof typeof ESIGN_SEGMENTS, id: UUID, body: SendForSignature) =>
    http.post<EnvelopeView>(`${P}/${ESIGN_SEGMENTS[subjectType]}/${id}/esign`, body),
  envelopes: (personId: UUID) => http.get<EnvelopeView[]>(`${P}/persons/${personId}/esign/envelopes`),
  refreshEnvelope: (id: UUID) => http.post<EnvelopeView>(`${P}/esign/envelopes/${id}/refresh`),
  cancelEnvelope: (id: UUID) => http.post<EnvelopeView>(`${P}/esign/envelopes/${id}/cancel`),
  registerNational: (id: UUID) => http.post<EnvelopeView>(`${P}/esign/envelopes/${id}/national-registration`),

  myLetters: () => http.get<LetterView[]>(`${P}/me/letters`),
  requestLetter: (body: LetterRequest) => http.post<LetterView>(`${P}/me/letters`, body),
  cancelMyLetter: (id: UUID) => http.post<LetterView>(`${P}/me/letters/${id}/cancel`),
  myLetterLink: (id: UUID) => http.get<DownloadLink>(`${P}/me/letters/${id}/link`),
  letters: (status?: string) => http.get<LetterView[]>(`${P}/letters`, { params: { status } }),
  issueLetter: (body: LetterRequest) => http.post<LetterView>(`${P}/letters`, body),
  retryLetter: (id: UUID) => http.post<LetterView>(`${P}/letters/${id}/retry`),
  letterLink: (id: UUID) => http.get<DownloadLink>(`${P}/letters/${id}/link`),

  // Core document templates (HTTP API only; People does not import the Core module)
  templateDefinitions: () => http.get<TemplateDefinition[]>('/core/document-template-definitions'),
  templates: () => http.get<TemplateView[]>('/core/document-templates'),
  createTemplate: (code: string) => http.post<TemplateView>('/core/document-templates', { code }),
  uploadTemplateVersion: (templateId: UUID, file: File, validFrom?: ISODate | null) =>
    http.post<TemplateView>(`/core/document-templates/${templateId}/versions`, fileForm(file), {
      params: { validFrom: validFrom ?? undefined },
    }),
  publishTemplateVersion: (templateId: UUID, versionId: UUID) =>
    http.post<TemplateView>(`/core/document-templates/${templateId}/versions/${versionId}/publish`),
};
