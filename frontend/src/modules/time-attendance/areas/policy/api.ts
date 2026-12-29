import { http, type ISODate, type UUID } from '@/shared/api';

/** `PolicyRules.KINDS` (BR-ATT-083): late/early tolerance (034), overtime detection (043), time off in lieu (050). */
export const POLICY_KINDS = ['TOLERANCE', 'OT_DETECTION', 'TOIL'] as const;
export type PolicyKind = (typeof POLICY_KINDS)[number];

/** `PolicyRules.TARGET_PRECEDENCE`, most specific first. */
export const TARGET_TYPES = ['EMPLOYMENT', 'ORG_UNIT', 'EMPLOYEE_GROUP', 'LEGAL_ENTITY', 'TENANT'] as const;
export type TargetType = (typeof TARGET_TYPES)[number];

export type PolicySetStatus = 'ACTIVE' | 'INACTIVE';

/** `PolicyStore.SetRow`; `rules` is the canonical JSON of the kind (validated by the server). */
export interface PolicySetRow {
  id: UUID;
  kind: PolicyKind;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  rules: Record<string, unknown>;
  status: PolicySetStatus;
  version: number;
}

/** `PolicyStore.AssignmentRow` (Pattern A, `validTo` exclusive). */
export interface PolicyAssignmentRow {
  id: UUID;
  kind: PolicyKind;
  policySetId: UUID;
  policySetCode: string;
  targetType: TargetType;
  legalEntityId?: UUID | null;
  orgUnitId?: UUID | null;
  employeeGroup?: string | null;
  employmentId?: UUID | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
  version: number;
}

export interface PolicySetInput {
  policyKind: PolicyKind;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  rules: Record<string, unknown>;
  status?: PolicySetStatus;
  version?: number;
}

export interface PolicyAssignmentInput {
  policyKind: PolicyKind;
  policySetId: UUID;
  targetType: TargetType;
  legalEntityId?: UUID | null;
  orgUnitId?: UUID | null;
  employeeGroup?: string | null;
  employmentId?: UUID | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
}

/** Starting rules per kind (the server fills the other defaults). */
export const RULE_TEMPLATES: Record<PolicyKind, Record<string, unknown>> = {
  TOLERANCE: {
    late: { graceMin: 5, mode: 'MINUTES', deductGrace: true },
    early: { graceMin: 5, mode: 'MINUTES', deductGrace: true },
  },
  OT_DETECTION: { mode: 'CONFIRM', minBlockMin: 30, roundingMin: 15 },
  TOIL: { allowed: true, ratio: 1, expiryMonths: 6, expiryAction: 'PAY', terminationAction: 'PAY', minutesPerDay: 480 },
};

// Dev3 ta-p2-r2 (D-ta-dev3-04): collective overtime agreement of a legal entity (condition of AUTO detection)
/** Core's document type of the signed agreement (`OtAgreementService.DOCUMENT_TYPE`), owned by the legal entity. */
export const OT_AGREEMENT_DOCUMENT_TYPE = 'ATT_OT_AGREEMENT';

/** `OtAgreementStore.AgreementRow` (Pattern A, `validTo` exclusive). */
export interface OtAgreementRow {
  id: UUID;
  legalEntityId: UUID;
  referenceNo: string;
  documentId: UUID;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
  version: number;
}

export interface OtAgreementInput {
  referenceNo: string;
  documentId: UUID;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
}
// end Dev3 ta-p2-r2

const BASE = '/attendance';

export const policyApi = {
  sets: (kind?: PolicyKind) => http.get<PolicySetRow[]>(`${BASE}/policy-sets`, { params: { kind } }),
  createSet: (body: PolicySetInput) => http.post<PolicySetRow>(`${BASE}/policy-sets`, body),
  updateSet: (id: UUID, body: PolicySetInput) => http.put<PolicySetRow>(`${BASE}/policy-sets/${id}`, body),
  assignments: (kind?: PolicyKind) =>
    http.get<PolicyAssignmentRow[]>(`${BASE}/policy-assignments`, { params: { kind } }),
  assign: (body: PolicyAssignmentInput) => http.post<PolicyAssignmentRow>(`${BASE}/policy-assignments`, body),
  end: (id: UUID, validTo: ISODate, version: number) =>
    http.post<PolicyAssignmentRow>(`${BASE}/policy-assignments/${id}/end`, { validTo, version }),
  // Dev3 ta-p2-r2 (D-ta-dev3-04)
  agreements: (legalEntityId: UUID) => http.get<OtAgreementRow[]>(`${BASE}/legal-entities/${legalEntityId}/ot-agreements`),
  createAgreement: (legalEntityId: UUID, body: OtAgreementInput) =>
    http.post<OtAgreementRow>(`${BASE}/legal-entities/${legalEntityId}/ot-agreements`, body),
  endAgreement: (id: UUID, validTo: ISODate, version: number) =>
    http.post<OtAgreementRow>(`${BASE}/ot-agreements/${id}/end`, { validTo, version }),
  /** Uploads the signed agreement to Core's document service, owned by the legal entity. */
  uploadAgreement: (legalEntityId: UUID, file: File) => {
    const form = new FormData();
    form.append('file', file);
    form.append('documentTypeCode', OT_AGREEMENT_DOCUMENT_TYPE);
    form.append('ownerEntityId', legalEntityId);
    form.append('title', file.name);
    return http.post<{ id: UUID; title?: string | null; status: string }>('/core/documents', form);
  },
  // end Dev3 ta-p2-r2
};
