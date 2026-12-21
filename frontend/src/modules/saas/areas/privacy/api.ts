import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * DPO workspace (EP-SAAS-06, `SaasPrivacyController`), tenant security administration (EP-SAAS-04,
 * `IdentityController`) and the tenant side of platform support access (EP-SAAS-03, `SupportAccessController`).
 * Types restate the backend records 1:1.
 */

// ================================================================================================ privacy

/** `PersonalDataInventoryService.Retention`: ISO-8601 periods (`P10Y`). */
export interface InventoryRetention {
  retentionPeriod?: string | null;
  legalFloor?: string | null;
  anchorEvent?: string | null;
  action?: string | null;
  platformDefault: boolean;
}

/** `PersonalDataInventoryService.Entry`; `classification` BASIC or SENSITIVE. */
export interface InventoryEntry {
  module: string;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  classification: string;
  piiClass?: string | null;
  lawfulBasis?: string | null;
  purposeVi?: string | null;
  purposeEn?: string | null;
  fields: string[];
  retentionCategory?: string | null;
  retention?: InventoryRetention | null;
  consentPurpose?: string | null;
}

/** `PrivacyProperties.Processor`. */
export interface Processor {
  name: string;
  role: string;
  service: string;
  location: string;
}

/** `PersonalDataCatalogue.ConsentPurpose`. */
export interface CataloguePurpose {
  code: string;
  module: string;
  subjectType: string;
  nameVi: string;
  nameEn?: string | null;
}

export interface Inventory {
  hostingLocation: string;
  processors: Processor[];
  entries: InventoryEntry[];
  consentPurposes: CataloguePurpose[];
  registeredModules: string[];
  missingModules: string[];
  categoriesWithoutRetention: string[];
}

/** `RetentionStore.PolicyRow`: periods are ISO-8601; `global` = the platform row (no tenant row). */
export interface RetentionPolicyRow {
  dataCategory: string;
  retentionPeriod: string;
  legalFloor?: string | null;
  anchorEvent?: string | null;
  action?: string | null;
  global: boolean;
}

/** `DpiaService.Section`; `toComplete` = a prompt the DPO fills in. */
export interface DpiaSection {
  code: string;
  titleVi: string;
  titleEn: string;
  lines: string[];
  toComplete: boolean;
}

export interface Dpia {
  tenantName: string;
  generatedAt: ISOInstant;
  hostingLocation: string;
  vendorDpiaReference?: string | null;
  sections: DpiaSection[];
  inventory: Inventory;
}

/** The JSON snapshot of a platform incident the tenant was notified of (`IncidentService.summary`). */
export interface IncidentSummary {
  title?: string | null;
  severity?: string | null;
  status?: string | null;
  dataCategories?: string[] | null;
  detectedAt?: string | null;
  confirmedAt?: string | null;
  containedAt?: string | null;
}

/** `TenantIncidentStore.TenantIncident` (`summary` is raw JSON). */
export interface TenantIncident {
  incidentId: UUID;
  summary: IncidentSummary | null;
  noticeDueAt?: ISOInstant | null;
  notifiedAt?: ISOInstant | null;
  noticeChannel?: string | null;
  noticeText?: string | null;
}

export const SUBJECT_TYPES = ['PERSON', 'CANDIDATE'] as const;

/** `ConsentService.Purpose`: module `tenant` for the tenant's own purposes (codes `tenant.*`). */
export interface Purpose {
  code: string;
  module: string;
  subjectType: string;
  nameVi: string;
  nameEn?: string | null;
  active: boolean;
  currentNoticeVersion?: number | null;
}

export interface DefinePurpose {
  code: string;
  subjectType: string;
  nameVi: string;
  nameEn?: string | null;
  active?: boolean | null;
}

/** `ConsentStore.NoticeRow`: DRAFT → PUBLISHED, immutable once published; `version` = optimistic lock. */
export interface Notice {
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

/** `ConsentService.NoticeRequest`; `version` is required on update. */
export interface NoticeRequest {
  titleVi: string;
  titleEn?: string | null;
  bodyVi: string;
  bodyEn?: string | null;
  validFrom: ISODate;
  requiresReconsent?: boolean | null;
  version?: number | null;
}

/** `ConsentStore.ConsentRow`: status GIVEN, WITHDRAWN or EXPIRED. */
export interface ConsentRow {
  id: UUID;
  subjectType: string;
  subjectId: UUID;
  purposeCode: string;
  noticeVersion?: string | null;
  status: string;
  channel?: string | null;
  givenAt?: ISOInstant | null;
  withdrawnAt?: ISOInstant | null;
  expiresAt?: ISOInstant | null;
  withdrawnChannel?: string | null;
}

export interface SubjectConsent {
  purposeCode: string;
  nameVi: string;
  nameEn?: string | null;
  notice?: Notice | null;
  consented: boolean;
  reconsentRequired: boolean;
  current?: ConsentRow | null;
}

/** `SaasPrivacyController.ConsentRequest`; channel PAPER (default) or DPO. */
export interface ConsentRequest {
  subjectType: string;
  subjectId: UUID;
  purposeCode: string;
  noticeVersion?: number | null;
  channel?: string | null;
}

export const CONSENT_STATUSES = ['GIVEN', 'WITHDRAWN', 'EXPIRED'] as const;
export const CONSENT_CHANNELS = ['PAPER', 'DPO'] as const;

// ------------------------------------------------------------------------------------------------ DSR

export const DSR_TYPES = ['ACCESS', 'RECTIFY', 'ERASE', 'RESTRICT', 'OBJECT', 'PORTABILITY', 'WITHDRAW_CONSENT'] as const;
export const DSR_CHANNELS = ['DPO', 'EMAIL', 'PAPER'] as const;
export const DSR_STATUSES = ['RECEIVED', 'VERIFYING', 'APPROVED', 'IN_PROGRESS', 'COMPLETED', 'REJECTED'] as const;
/** Types whose approval assembles an export archive. */
export const EXPORT_TYPES = ['ACCESS', 'PORTABILITY'];

/** One module's answer in `fanoutStatus` (`DsrFanoutConsumer`). */
export interface FanoutEntry {
  status: string;
  mode?: string | null;
  retainedUntil?: ISODate | null;
  reason?: string | null;
  error?: string | null;
  attempts?: number | null;
  cleared?: string[] | null;
  retained?: string[] | null;
  objectKey?: string | null;
  at?: string | null;
  withdrawn?: string[] | null;
}

/** An evidence entry (`kind` COMPLETION…). */
export interface EvidenceEntry {
  kind?: string;
  note?: string;
  at?: string;
  by?: string;
  references?: string[];
  exportArchive?: string;
  exportSha256?: string;
  [k: string]: unknown;
}

/** `DsrStore.DsrRow` (`fanoutStatus` / `evidence` are raw JSON). */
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
  status: string;
  verificationMethod?: string | null;
  verifiedAt?: ISOInstant | null;
  verifiedBy?: UUID | null;
  decidedAt?: ISOInstant | null;
  decidedBy?: UUID | null;
  decisionNote?: string | null;
  fanoutStatus?: Record<string, FanoutEntry> | null;
  exportObjectKey?: string | null;
  exportSha256?: string | null;
  evidence?: EvidenceEntry[] | null;
  evidenceDocId?: UUID | null;
  completedAt?: ISOInstant | null;
  completedBy?: UUID | null;
  createdBy?: UUID | null;
  updatedAt?: ISOInstant | null;
  version: number;
}

/** `DsrService.DsrView`. */
export interface DsrView {
  request: DsrRow;
  overdue: boolean;
  dueSoon: boolean;
  handlersFinished: boolean;
  legalHolds: string[];
}

export interface OpenDsr {
  subjectType: string;
  subjectId: UUID;
  requestType: string;
  channel: string;
  purposeCode?: string | null;
  description?: string | null;
  receivedAt?: ISOInstant | null;
}

export interface DsrCompletion {
  note: string;
  documentId?: UUID | null;
  references?: string[] | null;
}

export interface ExportLink {
  url: string;
  objectKey: string;
  sha256?: string | null;
}

const PRIVACY = '/saas/privacy';

export const privacyApi = {
  inventory: () => http.get<Inventory>(`${PRIVACY}/inventory`),
  inventoryExcel: () => http.download(`${PRIVACY}/inventory/export`),
  retention: () => http.get<RetentionPolicyRow[]>(`${PRIVACY}/retention-policies`),
  dpia: () => http.get<Dpia>(`${PRIVACY}/dpia`),
  dpiaHtml: () => http.download(`${PRIVACY}/dpia/html`),
  incidents: () => http.get<TenantIncident[]>(`${PRIVACY}/incidents`),

  purposes: () => http.get<Purpose[]>(`${PRIVACY}/consent-purposes`),
  definePurpose: (body: DefinePurpose) => http.post<Purpose>(`${PRIVACY}/consent-purposes`, body),
  notices: (purpose?: string) => http.get<Notice[]>(`${PRIVACY}/consent-notices`, { params: { purpose } }),
  createNotice: (purpose: string, body: NoticeRequest) =>
    http.post<Notice>(`${PRIVACY}/consent-purposes/${encodeURIComponent(purpose)}/notices`, body),
  updateNotice: (id: UUID, body: NoticeRequest) => http.put<Notice>(`${PRIVACY}/consent-notices/${id}`, body),
  publishNotice: (id: UUID, version: number) => http.post<Notice>(`${PRIVACY}/consent-notices/${id}/publish`, { version }),

  register: (params: { purpose?: string; status?: string; limit?: number }) =>
    http.get<ConsentRow[]>(`${PRIVACY}/consents`, { params: { ...params } }),
  subject: (subjectType: string, subjectId: UUID) =>
    http.get<SubjectConsent[]>(`${PRIVACY}/consents/subjects/${subjectType}/${subjectId}`),
  history: (subjectType: string, subjectId: UUID) =>
    http.get<ConsentRow[]>(`${PRIVACY}/consents/subjects/${subjectType}/${subjectId}/history`),
  recordConsent: (body: ConsentRequest) => http.post<ConsentRow>(`${PRIVACY}/consents`, body),
  withdrawConsent: (body: ConsentRequest) => http.post<ConsentRow>(`${PRIVACY}/consents/withdraw`, body),

  dsrList: (params: { status?: string; subjectId?: UUID; limit?: number }) =>
    http.get<DsrView[]>(`${PRIVACY}/dsr`, { params: { ...params } }),
  dsr: (id: UUID) => http.get<DsrView>(`${PRIVACY}/dsr/${id}`),
  openDsr: (body: OpenDsr) => http.post<DsrView>(`${PRIVACY}/dsr`, body),
  verifyDsr: (id: UUID, method: string) => http.post<DsrView>(`${PRIVACY}/dsr/${id}/verify`, { method }),
  approveDsr: (id: UUID, note?: string | null) => http.post<DsrView>(`${PRIVACY}/dsr/${id}/approve`, { note: note ?? null }),
  rejectDsr: (id: UUID, note: string) => http.post<DsrView>(`${PRIVACY}/dsr/${id}/reject`, { note }),
  completeDsr: (id: UUID, body: DsrCompletion) => http.post<DsrView>(`${PRIVACY}/dsr/${id}/complete`, body),
  dsrExport: (id: UUID) => http.get<ExportLink>(`${PRIVACY}/dsr/${id}/export`),
  /** Announces the request again: the fan-out re-runs only the FAILED modules (409 `nothing-to-retry`). */
  retryDsr: (id: UUID) => http.post<DsrView>(`${PRIVACY}/dsr/${id}/retry`),
};

// ================================================================================================ identity

/** `IdentityPolicy` (product rules, BR-SAAS-038/039/043/045). */
export interface IdentityPolicy {
  passwordMinLength: number;
  passwordMinUpper: number;
  passwordMinLower: number;
  passwordMinDigits: number;
  passwordMinSpecial: number;
  passwordHistory: number;
  passwordMaxAgeDays?: number | null;
  passwordBreachedCheck: boolean;
  lockoutMaxFailures: number;
  lockoutMinutes: number;
  mfaExtraRoleCodes: string[];
  mfaEssRequired: boolean;
  mfaEmailOtpAllowed: boolean;
  sessionIdleMinutes: number;
  sessionMaxHours: number;
  sessionMaxConcurrent?: number | null;
  activationLinkHours: number;
  activationMaxResends: number;
}

/** `IdentityAccessService.PolicyView`; `version` 0 while the tenant runs on the defaults. */
export interface PolicyView {
  policy: IdentityPolicy;
  version: number;
  defaults: boolean;
  syncStatus?: string | null;
  syncedAt?: ISOInstant | null;
  syncError?: string | null;
  privilegedRoles: string[];
}

export interface LogoutResult {
  userAccountId: UUID;
  sessionsEnded: number;
}

export interface TenantLogoutResult {
  usersLoggedOut: number;
}

/** `IdentitySyncService.Enforcement`. */
export interface Enforcement {
  users: number;
  required: number;
  changed: number;
}

export const ACTIVATION_STATUSES = ['SENT', 'ALREADY_ACTIVE', 'SKIPPED_NO_EMAIL', 'SKIPPED_STATUS', 'FAILED', 'NOT_FOUND'] as const;

/** `EssActivationService.Item`. */
export interface ActivationItem {
  userAccountId: UUID;
  login?: string | null;
  displayName?: string | null;
  status: string;
  reason?: string | null;
  expiresAt?: ISOInstant | null;
  sentCount: number;
}

export interface BatchResult {
  batchId: UUID;
  counts: Record<string, number>;
  items: ActivationItem[];
}

export const SECURITY_EVENT_TYPES = ['LOGIN', 'LOGIN_ERROR', 'LOCKOUT', 'PASSWORD_CHANGED', 'MFA_ENROLLED', 'MFA_REMOVED', 'SESSION_REVOKED'] as const;

export interface SecurityEventRow {
  at: ISOInstant;
  type: string;
  userAccountId?: UUID | null;
  login?: string | null;
  error?: string | null;
  ipAddress?: string | null;
}

export interface SecurityActionRow {
  at: ISOInstant;
  action: string;
  targetUserAccountId?: UUID | null;
  actorUserAccountId?: UUID | null;
  outcome?: string | null;
  detail?: string | null;
}

/** `SecurityReportService.Report` (window at most 92 days). */
export interface SecurityReport {
  from: ISOInstant;
  to: ISOInstant;
  counts: Record<string, number>;
  lockedUsers: number;
  activeUsers: number;
  mfaRequired: number;
  mfaEnrolled: number;
  mfaMissing: number;
  events: SecurityEventRow[];
  actions: SecurityActionRow[];
}

// ------------------------------------------------------------------------------------------------ SSO (BR-SAAS-040/041)

export const SSO_PRESETS = ['GOOGLE', 'ENTRA', 'OIDC', 'SAML'] as const;
export const SSO_MATCH_CLAIMS = ['EMAIL', 'UPN', 'EMPLOYEE_CODE'] as const;

/** `SsoConnection`: the client secret is never returned. */
export interface SsoConnection {
  alias: string;
  preset: (typeof SSO_PRESETS)[number];
  displayName: string;
  issuer?: string | null;
  clientId?: string | null;
  entraTenant?: string | null;
  authorizationUrl?: string | null;
  tokenUrl?: string | null;
  jwksUrl?: string | null;
  samlEntityId?: string | null;
  samlSsoUrl?: string | null;
  samlSigningCert?: string | null;
  matchClaim: (typeof SSO_MATCH_CLAIMS)[number];
  claimName?: string | null;
  emailDomains: string[];
  jitLink: boolean;
  enabled: boolean;
}

/** `SsoService.ConnectionRequest`; `clientSecret` null on update = keep the stored one. */
export type SsoConnectionRequest = SsoConnection & { clientSecret?: string | null };

/** `SsoService.ConnectionView`. */
export interface SsoConnectionView {
  id: UUID;
  brokerAlias: string;
  connection: SsoConnection;
  clientSecretSet: boolean;
  syncStatus: string;
  syncError?: string | null;
  syncedAt?: ISOInstant | null;
  version: number;
  redirectUri: string;
  /** Last successful test sign-in through the connection ("SSO only" needs one, D-dev3-09). */
  testLoginAt?: ISOInstant | null;
  /** BFF login with Keycloak's IdP hint, back to this screen with `?tested=<id>`. */
  testLoginUrl: string;
}

/** `SsoService.PolicyView`: roles whose users must sign in through SSO. */
export interface SsoPolicyView {
  ssoOnlyRoleCodes: string[];
  ownerPasswordKept: boolean;
  version: number;
  enabledConnections: number;
  testedConnections: number;
  /** Owners / Tenant Admins who can still sign in with a password and MFA (D-dev3-09). */
  localAdmins: number;
}

const IDENTITY = '/saas/identity';

export const identityApi = {
  policy: () => http.get<PolicyView>(`${IDENTITY}/policy`),
  updatePolicy: (policy: IdentityPolicy, version: number) =>
    http.put<PolicyView>(`${IDENTITY}/policy`, policy, { params: { version } }),
  pushPolicy: () => http.post<PolicyView>(`${IDENTITY}/policy/push`),
  forceLogout: (userAccountId: UUID) => http.post<LogoutResult>(`${IDENTITY}/users/${userAccountId}/logout`),
  logoutAll: () => http.post<TenantLogoutResult>(`${IDENTITY}/sessions/logout-all`),
  resetMfa: (userAccountId: UUID) => http.post<void>(`${IDENTITY}/users/${userAccountId}/mfa/reset`),
  enforceMfa: () => http.post<Enforcement>(`${IDENTITY}/mfa/enforce`),
  activate: (userAccountIds: UUID[]) => http.post<BatchResult>(`${IDENTITY}/ess-activations`, { userAccountIds }),
  resend: (userAccountId: UUID) => http.post<ActivationItem>(`${IDENTITY}/ess-activations/${userAccountId}/resend`),
  activations: (params: { batchId?: UUID; status?: string }) =>
    http.get<ActivationItem[]>(`${IDENTITY}/ess-activations`, { params: { ...params } }),
  withoutEmail: () => http.get<ActivationItem[]>(`${IDENTITY}/ess-activations/without-email`),
  report: (params: { from?: ISOInstant; to?: ISOInstant }) => http.get<SecurityReport>(`${IDENTITY}/security-report`, { params: { ...params } }),
  reportCsv: (params: { from?: ISOInstant; to?: ISOInstant }) => http.download(`${IDENTITY}/security-report.csv`, { params: { ...params } }),
  ssoConnections: () => http.get<SsoConnectionView[]>(`${IDENTITY}/sso/connections`),
  createSso: (body: SsoConnectionRequest) => http.post<SsoConnectionView>(`${IDENTITY}/sso/connections`, body),
  updateSso: (id: UUID, version: number, body: SsoConnectionRequest) =>
    http.put<SsoConnectionView>(`${IDENTITY}/sso/connections/${id}`, body, { params: { version } }),
  pushSso: (id: UUID) => http.post<SsoConnectionView>(`${IDENTITY}/sso/connections/${id}/push`),
  /** Records the test sign-in the caller just made through the connection (token claim `identity_provider`). */
  testSso: (id: UUID) => http.post<SsoConnectionView>(`${IDENTITY}/sso/connections/${id}/test-login`),
  deleteSso: (id: UUID) => http.delete<void>(`${IDENTITY}/sso/connections/${id}`),
  ssoPolicy: () => http.get<SsoPolicyView>(`${IDENTITY}/sso/policy`),
  updateSsoPolicy: (body: { ssoOnlyRoleCodes: string[]; ownerPasswordKept: boolean; version: number }) =>
    http.put<SsoPolicyView>(`${IDENTITY}/sso/policy`, body),
};

// ================================================================================================ support access

export const GRANT_STATUSES = ['REQUESTED', 'APPROVED', 'ACTIVE', 'EXPIRED', 'REVOKED', 'REJECTED'] as const;
export const ACCESS_ACTIONS = ['SESSION_START', 'VIEW', 'CHANGE', 'EXPORT', 'SESSION_END'] as const;

/** The counts written when a grant ends (`SupportGrantService`), plus the request snapshot. */
export interface SessionSummary {
  requests?: number;
  views?: number;
  changes?: number;
  exports?: number;
  firstAccessAt?: string | null;
  lastAccessAt?: string | null;
  endReason?: string | null;
  /** D-dev3-06: users the operator viewed as (grants allowing impersonation). */
  impersonatedUsers?: string[] | null;
  [k: string]: unknown;
}

/** `SupportGrantService.GrantView`. */
export interface GrantView {
  id: UUID;
  tenantId: UUID;
  operatorId: UUID;
  operatorName?: string | null;
  ticketRef: string;
  modules: string[];
  accessMode: string;
  includesSensitive: boolean;
  reason?: string | null;
  requestedHours: number;
  status: string;
  decidedBy?: UUID | null;
  decidedAt?: ISOInstant | null;
  decisionNote?: string | null;
  validFrom?: ISOInstant | null;
  validTo?: ISOInstant | null;
  workflowInstanceId?: UUID | null;
  firstUsedAt?: ISOInstant | null;
  endedAt?: ISOInstant | null;
  endReason?: string | null;
  sessionSummary?: SessionSummary | null;
  createdAt: ISOInstant;
  /** BR-SAAS-035: the operator may view as a user inside this grant. */
  allowsImpersonation?: boolean;
}

/** `OperatorAccessLogService.Entry`. */
export interface AccessLogEntry {
  id: UUID;
  occurredAt: ISOInstant;
  operatorId: UUID;
  operatorName?: string | null;
  accessType: string;
  supportGrantId?: UUID | null;
  ticketRef?: string | null;
  reason?: string | null;
  action: string;
  modules: string[];
  objectType?: string | null;
  auditEventId?: UUID | null;
  detail?: Record<string, unknown> | null;
  clientIp?: string | null;
  tenantId?: UUID | null;
}

export interface AccessLogFilter {
  from?: ISOInstant;
  to?: ISOInstant;
  operatorId?: UUID;
  supportGrantId?: UUID;
  action?: string;
  limit?: number;
}

export const supportApi = {
  grants: (status?: string) => http.get<GrantView[]>('/saas/support-grants', { params: { status } }),
  grant: (id: UUID) => http.get<GrantView>(`/saas/support-grants/${id}`),
  revoke: (id: UUID) => http.post<GrantView>(`/saas/support-grants/${id}/revoke`),
  accessLog: (filter: AccessLogFilter) => http.get<AccessLogEntry[]>('/saas/operator-access-log', { params: { ...filter } }),
  accessLogExcel: (filter: AccessLogFilter, lang: string) =>
    http.download('/saas/operator-access-log/export', { params: { ...filter, limit: undefined, lang } }),
};

// ================================================================================================ lookups (Core, People)

/** Core `UserService.UserView`, the fields used here. */
export interface UserLookup {
  id: UUID;
  login: string;
  displayName?: string | null;
  email?: string | null;
  status: string;
  personId?: UUID | null;
  employmentId?: UUID | null;
}

export interface RoleLookup {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
}

/** People `EmployeeDirectoryService.EmployeeRow`, the fields used here. */
export interface EmployeeLookup {
  employmentId: UUID;
  personId: UUID;
  employeeNo: string;
  fullName: string;
  status?: string | null;
}

export interface PersonLookup {
  id: UUID;
  fullName: string;
}

export interface PageOf<T> {
  items: T[];
  page?: number;
  size?: number;
  total?: number;
}

export const lookupApi = {
  users: (params: { q?: string; status?: string; page?: number; size?: number }) =>
    http.get<PageOf<UserLookup>>('/core/users', { params: { ...params } }),
  user: (id: UUID) => http.get<UserLookup>(`/core/users/${id}`),
  roles: () => http.get<RoleLookup[]>('/core/roles'),
  employees: (q?: string) => http.get<PageOf<EmployeeLookup>>('/people/employees', { params: { q, size: 20 } }),
  person: (id: UUID) => http.get<PersonLookup>(`/people/persons/${id}`),
};
