import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { idpLoginUrl } from '@/shared/auth';

/**
 * Employee self-service of the SaaS Platform (EP-SAAS-04/06/08). Types restate the backend records 1:1:
 * `IdentityAccessService.LogoutResult` (`IdentityController`), `ConsentService.SubjectConsent`,
 * `ConsentStore.NoticeRow` / `ConsentRow`, `DsrService.DsrView` / `SelfRequest` / `ExportLink` and
 * `DsrStore.DsrRow` (`EssPrivacyController`).
 */

// ------------------------------------------------------------------------------------------------ account & security

/** `POST /saas/identity/me/logout-everywhere`: every Keycloak session of the caller ended. */
export interface LogoutResult {
  userAccountId: UUID;
  sessionsEnded: number;
}

/**
 * Keycloak application-initiated actions (AIA) the account page hands off to: the password and the authenticator app
 * are never entered in the SPA (ADR-0005). The BFF forwards `kc_action` to Keycloak's authorisation endpoint and
 * comes back to `redirect`.
 */
export type KeycloakAction = 'UPDATE_PASSWORD' | 'CONFIGURE_TOTP';

export function keycloakActionUrl(action: KeycloakAction, returnTo: string): string {
  return idpLoginUrl(returnTo, { kcAction: action });
}

// ------------------------------------------------------------------------------------------------ my privacy

export interface ConsentNotice {
  id: UUID;
  purposeCode: string;
  versionNo: number;
  titleVi: string;
  titleEn?: string | null;
  bodyVi: string;
  bodyEn?: string | null;
  validFrom: ISODate;
  requiresReconsent: boolean;
  status: string;
  publishedAt?: ISOInstant | null;
  version: number;
}

/** A consent record: `status` GIVEN, WITHDRAWN or EXPIRED; `noticeVersion` is the version the person saw. */
export interface ConsentRecord {
  id: UUID;
  subjectType: string;
  subjectId: UUID;
  purposeCode: string;
  noticeVersion?: string | null;
  status: string;
  channel: string;
  givenAt?: ISOInstant | null;
  withdrawnAt?: ISOInstant | null;
  expiresAt?: ISOInstant | null;
  withdrawnChannel?: string | null;
}

/** One purpose with the notice in force (null when none is published) and the person's current consent. */
export interface SubjectConsent {
  purposeCode: string;
  nameVi: string;
  nameEn?: string | null;
  notice?: ConsentNotice | null;
  consented: boolean;
  reconsentRequired: boolean;
  current?: ConsentRecord | null;
}

export const DSR_TYPES = ['ACCESS', 'PORTABILITY', 'RECTIFY', 'ERASE', 'RESTRICT', 'OBJECT', 'WITHDRAW_CONSENT'] as const;
export type DsrType = (typeof DSR_TYPES)[number];

/** Types whose answer is an export archive the person downloads (`DsrService.EXPORT_TYPES`). */
export const EXPORT_TYPES: readonly string[] = ['ACCESS', 'PORTABILITY'];

export interface DsrRow {
  id: UUID;
  subjectType: string;
  subjectId: UUID;
  requestType: string;
  channel: string;
  purposeCode?: string | null;
  description?: string | null;
  receivedAt: ISOInstant;
  dueAt: ISOInstant;
  deadlineDays?: number | null;
  /** RECEIVED, VERIFYING, APPROVED, IN_PROGRESS, COMPLETED or REJECTED. */
  status: string;
  verificationMethod?: string | null;
  verifiedAt?: ISOInstant | null;
  verifiedBy?: UUID | null;
  decidedAt?: ISOInstant | null;
  decidedBy?: UUID | null;
  decisionNote?: string | null;
  fanoutStatus?: unknown;
  exportObjectKey?: string | null;
  exportSha256?: string | null;
  evidence?: unknown;
  evidenceDocId?: UUID | null;
  completedAt?: ISOInstant | null;
  completedBy?: UUID | null;
  createdBy?: UUID | null;
  updatedAt: ISOInstant;
  version: number;
}

export interface DsrView {
  request: DsrRow;
  overdue: boolean;
  dueSoon: boolean;
  handlersFinished: boolean;
  legalHolds: string[];
}

export interface SelfRequest {
  requestType: DsrType;
  purposeCode?: string | null;
  description?: string | null;
}

export interface ExportLink {
  url: string;
  objectKey: string;
  sha256?: string | null;
}

const PRIVACY = '/saas/me/privacy';

/** My account's security state (`IdentityAccessService.MyIdentity`, US-SAAS-054). */
export interface MySession {
  id: string;
  ipAddress?: string | null;
  started?: ISOInstant | null;
  lastAccess?: ISOInstant | null;
  clients: string[];
  /** The session of this browser (token `sid`). */
  current: boolean;
}

export interface MyIdentity {
  identityId: UUID;
  /** PASSWORD or EMAIL_OTP (former employee). */
  loginMode: string;
  hasPassword: boolean;
  mfaEnrolled: boolean;
  mfaRequired: boolean;
  sessions: MySession[];
}

/** `IdentityLinkService.LinkCode`: a one-time code (15 minutes) to enter from my other account (BR-SAAS-044). */
export interface LinkCode {
  code: string;
  expiresAt: ISOInstant;
}

/** `IdentityLinkService.LinkView`: my account in `target` uses the identity I sign in with in `home`. */
export interface IdentityLink {
  id: UUID;
  homeTenantId: UUID;
  homeName?: string | null;
  targetTenantId: UUID;
  targetName?: string | null;
  linkedAt?: ISOInstant | null;
}

/** `IdentityLinkService.TenantChoice`: a tenant I can switch to (the current one first). */
export interface TenantChoice {
  tenantId: UUID;
  slug?: string | null;
  name?: string | null;
  current: boolean;
}

export const essApi = {
  me: () => http.get<MyIdentity>('/saas/identity/me'),
  linkCode: () => http.post<LinkCode>('/saas/identity/me/links/code'),
  /** Needs a fresh MFA sign-in (403 `step-up-required`). */
  redeemLink: (code: string) => http.post<IdentityLink>('/saas/identity/me/links', { code }),
  links: () => http.get<IdentityLink[]>('/saas/identity/me/links'),
  /** Needs a fresh MFA sign-in (403 `step-up-required`). */
  unlink: (id: UUID) => http.delete<void>(`/saas/identity/me/links/${id}`),
  tenants: () => http.get<TenantChoice[]>('/saas/identity/me/tenants'),
  endSession: (sessionId: string) => http.delete<MyIdentity>(`/saas/identity/me/sessions/${encodeURIComponent(sessionId)}`),
  logoutEverywhere: () => http.post<LogoutResult>('/saas/identity/me/logout-everywhere'),

  consents: () => http.get<SubjectConsent[]>(`${PRIVACY}/consents`),
  giveConsent: (purpose: string, noticeVersion: number) =>
    http.post<ConsentRecord>(`${PRIVACY}/consents/${encodeURIComponent(purpose)}`, { noticeVersion }),
  withdrawConsent: (purpose: string) =>
    http.post<ConsentRecord>(`${PRIVACY}/consents/${encodeURIComponent(purpose)}/withdraw`),
  requests: () => http.get<DsrView[]>(`${PRIVACY}/requests`),
  openRequest: (body: SelfRequest) => http.post<DsrView>(`${PRIVACY}/requests`, body),
  /** Signed link to my own export archive, released once the DPO completed the request (409 before). */
  myExport: (id: UUID) => http.get<ExportLink>(`${PRIVACY}/requests/${id}/export`),
};

// ------------------------------------------------------------------------------------------------ leaver access

/**
 * Former employees sign in with a one-time code sent to their personal e-mail (US-SAAS-027, BR-SAAS-045). The code is
 * Keycloak's (e-mail OTP authenticator, SP-8): `LeaverLoginPage` hands over with `reauthenticate(…, { loginHint })`.
 */

/** Payroll's SELF permissions of the derived FORMER_EMPLOYEE role (`PayrollPermissions`, not importable here). */
export const LEAVER_PERMISSIONS = { PAYSLIP_SELF: 'pay.payslip.self', PIT_SELF: 'pay.pit.self' } as const;

/** Paths of Payroll's ESS pages the leaver may reach (`modules/payroll/areas/ess/routes.tsx`). */
export const LEAVER_PATHS = { payslips: '/payroll/me/payslips', tax: '/payroll/me/tax' } as const;
