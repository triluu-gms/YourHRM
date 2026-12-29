import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Phase-2 profile: emergency contacts (BR-PPL-018), certificates and OSH training (BR-PPL-019), VNeID verification
 * (BR-PPL-012) and personal data change requests through ESS (BR-PPL-022).
 */

export const ProfileCodeLists = { RELATIONSHIP: 'RELATIONSHIP', CERTIFICATE_TYPE: 'CERTIFICATE_TYPE' } as const;

/** `EmergencyContactService.ContactView`. */
export interface EmergencyContactView {
  id: UUID;
  personId: UUID;
  fullName: string;
  relationshipCode?: string | null;
  phone: string;
  altPhone?: string | null;
  email?: string | null;
  addressText?: string | null;
  priority: number;
  familyMemberId?: UUID | null;
  version: number;
}

export interface EmergencyContactData {
  fullName: string;
  relationshipCode?: string | null;
  phone: string;
  altPhone?: string | null;
  email?: string | null;
  addressText?: string | null;
  priority?: number | null;
}

export interface LegacyNote {
  contactId: UUID;
  text: string;
}

export interface MissingContact {
  personId: UUID;
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  contacts: number;
  required: number;
}

/** `CertificateService.CertificateView`. */
export interface CertificateView {
  id: UUID;
  personId: UUID;
  certificateTypeCode: string;
  name: string;
  issuer?: string | null;
  certificateNo?: string | null;
  issueDate?: ISODate | null;
  expiryDate?: ISODate | null;
  safetyTraining: boolean;
  status: 'ACTIVE' | 'EXPIRED' | 'REVOKED';
  source?: string | null;
  scanDocumentId?: UUID | null;
  version: number;
}

export interface CertificateData {
  certificateTypeCode: string;
  name: string;
  issuer?: string | null;
  certificateNo?: string | null;
  issueDate?: ISODate | null;
  expiryDate?: ISODate | null;
  safetyTraining: boolean;
}

export interface SafetyStatus {
  personId: UUID;
  required: boolean;
  valid: boolean;
  validUntil?: ISODate | null;
  reasons: string[];
}

export interface ExpiringCertificate {
  id: UUID;
  personId: UUID;
  employeeNo?: string | null;
  fullName: string;
  name: string;
  certificateTypeCode: string;
  expiryDate: ISODate;
  daysLeft: number;
  safetyTraining: boolean;
}

/** `IdentityVerificationService.VerificationView` (field names only, never values). */
export interface VerificationView {
  id: UUID;
  personId: UUID;
  method: string;
  assuranceLevel: number;
  providerCode?: string | null;
  context?: string | null;
  outcome: 'VERIFIED' | 'MISMATCH' | 'FAILED';
  matchedFields: string[];
  mismatchedFields: string[];
  failureReason?: string | null;
  verifiedAt: ISOInstant;
}

export const CHANGE_REQUEST_TYPES = ['CONTACT', 'EMERGENCY_CONTACT', 'ADDRESS', 'NAME', 'IDENTITY', 'EDUCATION', 'CERTIFICATE'] as const;
export type ChangeRequestType = (typeof CHANGE_REQUEST_TYPES)[number];

/** `PersonalChangeRequestService.RequestView`; a national id in `values` is shown as its last 4 characters. */
export interface ChangeRequestView {
  id: UUID;
  personId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  requestType: ChangeRequestType;
  channel: string;
  changedFields: string[];
  values: Record<string, unknown>;
  effectiveDate?: ISODate | null;
  directUpdate: boolean;
  evidenceDocumentId?: UUID | null;
  status: string;
  employeeNote?: string | null;
  decisionNote?: string | null;
  decidedAt?: ISOInstant | null;
  appliedAt?: ISOInstant | null;
  createdAt: ISOInstant;
  version: number;
}

export interface ChangeRequestBody {
  requestType: ChangeRequestType;
  effectiveDate?: ISODate | null;
  values: Record<string, unknown>;
  evidenceDocumentId?: UUID | null;
  note?: string | null;
}

const P = '/people';

export const profileApi = {
  emergencyContacts: (personId: UUID) => http.get<EmergencyContactView[]>(`${P}/persons/${personId}/emergency-contacts`),
  addEmergencyContact: (personId: UUID, body: EmergencyContactData) =>
    http.post<EmergencyContactView>(`${P}/persons/${personId}/emergency-contacts`, body),
  changeEmergencyContact: (personId: UUID, id: UUID, version: number, contact: EmergencyContactData) =>
    http.put<EmergencyContactView>(`${P}/persons/${personId}/emergency-contacts/${id}`, { version, contact }),
  removeEmergencyContact: (personId: UUID, id: UUID) => http.delete(`${P}/persons/${personId}/emergency-contacts/${id}`),
  legacyNotes: (personId: UUID) => http.get<LegacyNote[]>(`${P}/persons/${personId}/emergency-contacts/legacy-notes`),
  convertLegacy: (personId: UUID, contactId: UUID, contact: EmergencyContactData) =>
    http.post<EmergencyContactView>(`${P}/persons/${personId}/emergency-contacts/convert-legacy`, { contactId, contact }),
  missingEmergencyContacts: () => http.get<MissingContact[]>(`${P}/emergency-contacts/missing`),
  myEmergencyContacts: () => http.get<EmergencyContactView[]>(`${P}/me/emergency-contacts`),

  certificates: (personId: UUID) => http.get<CertificateView[]>(`${P}/persons/${personId}/certificates`),
  addCertificate: (personId: UUID, body: CertificateData) => http.post<CertificateView>(`${P}/persons/${personId}/certificates`, body),
  changeCertificate: (personId: UUID, id: UUID, version: number, certificate: CertificateData) =>
    http.put<CertificateView>(`${P}/persons/${personId}/certificates/${id}`, { version, certificate }),
  revokeCertificate: (personId: UUID, id: UUID, version: number) =>
    http.post<CertificateView>(`${P}/persons/${personId}/certificates/${id}/revoke`, { version }),
  attachCertificateScan: (personId: UUID, id: UUID, documentId: UUID) =>
    http.put<CertificateView>(`${P}/persons/${personId}/certificates/${id}/scan`, { documentId }),
  safetyTraining: (personId: UUID) => http.get<SafetyStatus>(`${P}/persons/${personId}/safety-training`),
  expiringCertificates: (days: number) => http.get<ExpiringCertificate[]>(`${P}/certificates/expiring`, { params: { days } }),

  verificationCapabilities: () => http.get<{ vneidAvailable: boolean; methods: string[] }>(`${P}/identity-verification/capabilities`),
  verifications: (personId: UUID) => http.get<VerificationView[]>(`${P}/persons/${personId}/identity-verifications`),
  verify: (personId: UUID, body: { method: string; capturedData: string; context?: string | null }) =>
    http.post<VerificationView>(`${P}/persons/${personId}/identity-verifications`, body),

  myChangeRequests: () => http.get<ChangeRequestView[]>(`${P}/me/change-requests`),
  submitChangeRequest: (body: ChangeRequestBody) => http.post<ChangeRequestView>(`${P}/me/change-requests`, body),
  uploadEvidence: (form: FormData) => http.post<{ id: UUID }>(`${P}/me/change-requests/evidence`, form),
  cancelChangeRequest: (id: UUID) => http.post<ChangeRequestView>(`${P}/me/change-requests/${id}/cancel`),
  changeRequests: (status?: string) => http.get<ChangeRequestView[]>(`${P}/personal-change-requests`, { params: { status } }),
  evidenceLink: (id: UUID) => http.get<{ url: string; expiresAt: ISOInstant }>(`${P}/personal-change-requests/${id}/evidence-link`),
};
