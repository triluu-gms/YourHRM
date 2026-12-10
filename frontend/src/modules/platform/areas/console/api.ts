import type { ISODate, ISOInstant, UUID } from '@/shared/api';
import { platformHttp as http } from './session';

/**
 * Operator back-office API of the console slice. Types restate the backend records 1:1:
 * `TenantCatalogueService` (console, catalogue), `TenantStore` / `TenantLifecycleService` / `ProvisioningService` /
 * `BillingPartyService` (tenant lifecycle), `CommercialStore` / `CommercialAdminService` (subscriptions,
 * entitlements, usage), `JobOpsStore` / `JobOperationsService` / `PlatformMaintenance` (jobs), `FeatureToggleService`,
 * `QuotaService`, `ReleaseNoticeStore` / `ReleaseNoticeService` and `TranslationBundleService`.
 */
type Decimal = number | string;

// ------------------------------------------------------------------------------------------------ console

export interface ConsoleMenuItem {
  key: string;
  labelVi: string;
  labelEn: string;
  path: string;
  roles: string[];
}

export interface ConsoleInfo {
  operatorId: UUID;
  roles: string[];
  menu: ConsoleMenuItem[];
}

export interface TenantEntry {
  id: UUID;
  slug: string;
  name: string;
  state: string;
  tier?: string | null;
  createdAt?: ISOInstant | null;
  activatedAt?: ISOInstant | null;
  modules: string[];
  planCode?: string | null;
  usageMonth?: ISODate | null;
  legalEntities: number;
  billablePersons?: Decimal | null;
  openSupportGrants: number;
}

// ------------------------------------------------------------------------------------------------ tenant lifecycle

export interface TenantRow {
  id: UUID;
  slug: string;
  name: string;
  state: string;
  suspensionMode?: string | null;
  tier?: string | null;
  defaultLocale?: string | null;
  timeZone?: string | null;
  ownerIdentityId?: UUID | null;
  activatedAt?: ISOInstant | null;
  stateChangedAt?: ISOInstant | null;
  createdAt?: ISOInstant | null;
  /** Keycloak realm of a DEDICATED tenant (`yhrm-t-<slug>`); null = the shared realm (SP-8 decision c). */
  identityRealm?: string | null;
  /** When the purge deleted that realm (the name stays for the purge certificate). */
  identityPurgedAt?: ISOInstant | null;
}

/**
 * Purge, identity step: a DEDICATED tenant's own realm, or a SHARED tenant's Organization with the accounts that
 * belong to it only. DELETED, NO_ORGANIZATION (nothing left to delete), ALREADY_DELETED or FAILED (run it again).
 */
export interface IdentityPurge {
  tenantId: UUID;
  tier?: string | null;
  realm?: string | null;
  organizationId?: string | null;
  usersDeleted?: number | null;
  usersKept?: number | null;
  status: 'DELETED' | 'NO_ORGANIZATION' | 'ALREADY_DELETED' | 'FAILED';
  purgedAt?: ISOInstant | null;
  error?: string | null;
}

export interface Transition {
  id: UUID;
  fromState?: string | null;
  fromMode?: string | null;
  toState: string;
  toMode?: string | null;
  reason?: string | null;
  actorType?: string | null;
  actorId?: UUID | null;
  occurredAt: ISOInstant;
}

export interface TenantView {
  tenant: TenantRow;
  transitions: Transition[];
}

/** Targets of `POST …/state` (US-SAAS-001). */
export const STATE_TARGETS = ['ACTIVE', 'SUSPENDED_READ_ONLY', 'SUSPENDED_LOCKED', 'TERMINATING', 'TERMINATED'] as const;

/** `TenantLifecycle.NEXT`: the valid next states; the API form of SUSPENDED carries the mode. */
const NEXT: Record<string, string[]> = {
  PROVISIONING: ['ACTIVE', 'TERMINATED'],
  TRIAL: ['ACTIVE', 'SUSPENDED_READ_ONLY', 'SUSPENDED_LOCKED', 'TERMINATING'],
  ACTIVE: ['SUSPENDED_READ_ONLY', 'SUSPENDED_LOCKED', 'TERMINATING'],
  SUSPENDED: ['ACTIVE', 'SUSPENDED_READ_ONLY', 'SUSPENDED_LOCKED', 'TERMINATING'],
  TERMINATING: ['ACTIVE', 'TERMINATED'],
  TERMINATED: [],
  PURGED: [],
};

/** API label of a tenant's status: SUSPENDED + mode → SUSPENDED_READ_ONLY / SUSPENDED_LOCKED. */
export function stateLabel(state: string, mode?: string | null): string {
  return state === 'SUSPENDED' && mode ? `SUSPENDED_${mode}` : state;
}

/** The targets the operator may pick from the tenant's current status (the backend re-checks). */
export function allowedTargets(state: string, mode?: string | null): string[] {
  const current = stateLabel(state, mode);
  return (NEXT[state] ?? []).filter((t) => t !== current);
}

export interface BillingPartyInput {
  buyerTaxCode: string;
  buyerName: string;
  buyerAddress: string;
  einvoiceEmail?: string | null;
  einvoiceReceiver?: string | null;
  active?: boolean | null;
  legalEntityIds?: UUID[] | null;
}

export interface BillingParty {
  id: UUID;
  buyerTaxCode: string;
  buyerName: string;
  buyerAddress: string;
  einvoiceEmail?: string | null;
  einvoiceReceiver?: string | null;
  active: boolean;
  version: number;
  legalEntityIds: UUID[];
}

export interface ProvisionTenant {
  slug: string;
  name: string;
  trial?: boolean | null;
  /** SHARED (default) or DEDICATED: a dedicated tenant gets its own Keycloak realm. */
  tier?: 'SHARED' | 'DEDICATED' | null;
  clusterId?: string | null;
  locale?: string | null;
  timeZone?: string | null;
  billingParty: {
    buyerTaxCode: string;
    buyerName: string;
    buyerAddress: string;
    einvoiceEmail?: string | null;
    einvoiceReceiver?: string | null;
  };
  legalEntity: {
    code: string;
    legalNameVi: string;
    legalNameEn?: string | null;
    taxCode: string;
    adminUnitCode?: string | null;
    addressLine?: string | null;
  };
  subscription: {
    planVersionId: UUID;
    billingCycle?: string | null;
    startDate: ISODate;
    endDate?: ISODate | null;
    committedSeats?: number | null;
    modules: { code: string; priceOverride?: number | null; committedSeats?: number | null }[];
  };
  owner: { email: string; fullName: string; locale?: string | null };
}

export interface StepView {
  step: string;
  status: string;
  startedAt?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  ref?: Record<string, unknown> | null;
  error?: string | null;
}

/** A provisioning run; `request` and `steps` are the stored JSON (raw on the wire). */
export interface Run {
  tenantId: UUID;
  id: UUID;
  status: string;
  request?: Partial<ProvisionTenant> | null;
  steps?: StepView[] | null;
  error?: string | null;
  startedBy?: UUID | null;
  startedAt?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  durationMs?: number | null;
}

/** `ProvisioningService.STEPS`, in order. */
export const PROVISIONING_STEPS = [
  'TENANT',
  'IDENTITY',
  'REFERENCE_DATA',
  'LEGAL_ENTITY',
  'OWNER_ACCOUNT',
  'LEGAL_PACK',
  'ENTITLEMENTS',
  'ACTIVATION',
] as const;

export interface Activation {
  tenantId: UUID;
  id: UUID;
  identityId?: UUID | null;
  email: string;
  status: string;
  expiresAt?: ISOInstant | null;
  sentAt?: ISOInstant | null;
  sentBy?: UUID | null;
  activatedAt?: ISOInstant | null;
}

// ------------------------------------------------------------------------------------------------ commercial

export interface PlanVersion {
  id: UUID;
  planCode: string;
  version: number;
  modules?: string | null;
  features?: string | null;
  limits?: string | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
}

export interface Subscription {
  id: UUID;
  planVersionId: UUID;
  planCode: string;
  planVersion: number;
  billingCycle: string;
  startDate: ISODate;
  endDate?: ISODate | null;
  committedSeats?: number | null;
  status: string;
}

export interface Entitlement {
  id: UUID;
  legalEntityId?: UUID | null;
  featureKey: string;
  enabled: boolean;
  limitValue?: Decimal | null;
  source: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
}

export interface SubscriptionItem {
  id: UUID;
  subscriptionId: UUID;
  itemCode: string;
  quantityBasis: string;
  startDate: ISODate;
  endDate?: ISODate | null;
  priceOverrideAmount?: Decimal | null;
  currencyCode?: string | null;
  committedSeats?: number | null;
}

export interface TenantCommercialView {
  tenant: { id: UUID; slug: string; name: string; state: string };
  subscriptions: Subscription[];
  entitlements: Entitlement[];
  modules: SubscriptionItem[];
}

export interface AssignSubscription {
  planVersionId: UUID;
  billingCycle?: string | null;
  startDate: ISODate;
  endDate?: ISODate | null;
  committedSeats?: number | null;
  trial?: boolean | null;
}

export interface GrantEntitlement {
  featureKey: string;
  legalEntityId?: UUID | null;
  enabled?: boolean | null;
  limitValue?: number | null;
  source?: string | null;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
}

export interface AddModule {
  code: string;
  startDate: ISODate;
  endDate?: ISODate | null;
  priceOverride?: number | null;
  quantityBasis?: string | null;
  committedSeats?: number | null;
}

export const MODULE_CODES = ['core', 'hr', 'att', 'pay', 'rec'] as const;
export const BILLING_CYCLES = ['MONTHLY', 'QUARTERLY', 'ANNUAL'] as const;
export const QUANTITY_BASES = ['PEPM', 'FLAT', 'USAGE'] as const;
export const ENTITLEMENT_SOURCES = ['ADDON', 'OVERRIDE', 'TRIAL'] as const;

export interface ModuleUsage {
  module: string;
  billablePersons?: Decimal | null;
  legalEntities: number;
  billedQuantity?: Decimal | null;
}

export interface UsageRow {
  tenantId: UUID;
  usageMonth: ISODate;
  measuredOn: ISODate;
  metric: string;
  module?: string | null;
  legalEntityId?: UUID | null;
  quantity: Decimal;
  source?: string | null;
  sourceRef?: string | null;
  detail?: string | null;
  frozen: boolean;
}

export interface UsageReport {
  tenantId: UUID;
  usageMonth: ISODate;
  monthEnd: ISODate;
  planCode?: string | null;
  planVersion?: number | null;
  committedSeats?: number | null;
  modules: ModuleUsage[];
  rows: UsageRow[];
}

// ------------------------------------------------------------------------------------------------ operations

export interface QueueCount {
  queue: string;
  jobType: string;
  state: string;
  jobs: number;
  oldest?: ISOInstant | null;
}

export interface DeadJob {
  tenantId: UUID;
  id: UUID;
  queue: string;
  jobType: string;
  attempts: number;
  lastError?: string | null;
  createdAt?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  pointer?: Record<string, unknown> | null;
}

export interface Resolved {
  tenantId: UUID;
  jobId: UUID;
  state: string;
}

export interface PartitionResult {
  parent: string;
  created: number;
  dropped: number;
  kept: number;
}

export interface MaintenanceReport {
  bus: PartitionResult[];
  usagePartitionsCreated: number;
  jobsPurged: number;
  errors: string[];
}

/**
 * A DEDICATED tenant's own identity realm against the shared realm (SP-8 decision c, `DedicatedRealmSyncService`).
 * `status`: UP_TO_DATE, OUTDATED, MISSING, SYNCED, FAILED, BUSY, UNREADABLE.
 */
export interface RealmSyncStatus {
  tenantId: UUID;
  slug: string;
  tenantState: string;
  realm: string;
  status: string;
  appliedFingerprint?: string | null;
  error?: string | null;
  /** Whether the realm accepts sign-ins: closed while the tenant is TERMINATING; null = unknown. */
  enabled?: boolean | null;
}

export interface RealmSyncReport {
  templateFingerprint: string;
  realms: RealmSyncStatus[];
}

export interface ToggleView {
  key: string;
  module?: string | null;
  descriptionVi?: string | null;
  descriptionEn?: string | null;
  rings: string[];
  effectiveFrom?: ISODate | null;
  optInAllowed: boolean;
  optedIn: boolean;
  on: boolean;
  reason: string;
}

export interface TenantToggles {
  tenantId: UUID;
  ring: string;
  ringReason?: string | null;
  toggles: ToggleView[];
}

export const RINGS = ['PILOT', 'EARLY', 'GENERAL'] as const;

export interface QuotaView {
  key: string;
  limit: number;
  defaultLimit: number;
  poolCapacity: number;
  source: string;
  reason?: string | null;
  updatedAt?: ISOInstant | null;
  updatedBy?: UUID | null;
}

export interface Notice {
  id: UUID;
  kind: string;
  versionLabel?: string | null;
  titleVi: string;
  titleEn: string;
  bodyVi: string;
  bodyEn: string;
  startsAt: ISOInstant;
  endsAt?: ISOInstant | null;
  status: string;
  warnings?: string[] | null;
  shortNoticeReason?: string | null;
  publishedAt?: ISOInstant | null;
  publishedBy?: UUID | null;
  createdAt?: ISOInstant | null;
  createdBy?: UUID | null;
}

export interface NoticeDraft {
  kind: string;
  versionLabel?: string | null;
  titleVi: string;
  titleEn: string;
  bodyVi: string;
  bodyEn: string;
  startsAt: ISOInstant;
  endsAt?: ISOInstant | null;
}

export interface NoticePublish {
  shortNoticeReason?: string | null;
  acknowledgeWarnings?: boolean | null;
}

export const NOTICE_KINDS = ['RELEASE_NOTE', 'MAINTENANCE'] as const;

export interface BundleEntry {
  key: string;
  vi?: string | null;
  en?: string | null;
  sourceVi?: string | null;
  sourceEn?: string | null;
  reviewed: boolean;
}

export interface Bundle {
  module: string;
  entries: BundleEntry[];
}

export interface ImportEntry {
  key: string;
  vi?: string | null;
  en?: string | null;
}

export interface ImportRequest {
  importRef?: string | null;
  entries: ImportEntry[];
}

export interface ImportReport {
  module: string;
  stored: number;
  errors?: Record<string, string> | null;
}

export const BUNDLE_MODULES = ['saas', 'core', 'hr', 'att', 'pay', 'rec'] as const;

// ------------------------------------------------------------------------------------------------ calls

const t = (id: UUID) => `/platform/tenants/${id}`;
const c = (id: UUID) => `/platform/commercial/tenants/${id}`;

export const consoleApi = {
  info: () => http.get<ConsoleInfo>('/platform/console'),
  catalogue: (params: { state?: string; q?: string }) =>
    http.get<TenantEntry[]>('/platform/console/tenants', { params }),
};

export const tenantsApi = {
  list: (params: { state?: string; limit?: number }) => http.get<TenantRow[]>('/platform/tenants', { params }),
  provision: (body: ProvisionTenant, idempotencyKey?: string) =>
    http.post<Run>('/platform/tenants', body, { idempotencyKey }),
  get: (id: UUID) => http.get<TenantView>(t(id)),
  changeState: (id: UUID, body: { target: string; reason: string }) => http.post<TenantView>(`${t(id)}/state`, body),
  purgeIdentity: (id: UUID, body: { reason: string }) => http.post<IdentityPurge>(`${t(id)}/purge/identity`, body),
  runs: (id: UUID) => http.get<Run[]>(`${t(id)}/provisioning-runs`),
  run: (runId: UUID) => http.get<Run>(`/platform/tenants/provisioning-runs/${runId}`),
  billingParties: (id: UUID) => http.get<BillingParty[]>(`${t(id)}/billing-parties`),
  addBillingParty: (id: UUID, body: BillingPartyInput) => http.post<BillingParty[]>(`${t(id)}/billing-parties`, body),
  updateBillingParty: (id: UUID, partyId: UUID, version: number, body: BillingPartyInput) =>
    http.put<BillingParty[]>(`${t(id)}/billing-parties/${partyId}`, body, { params: { version } }),
  activations: (id: UUID) => http.get<Activation[]>(`${t(id)}/owner-activations`),
  resendActivation: (id: UUID) => http.post<Activation[]>(`${t(id)}/owner-activations`),
};

export const commercialApi = {
  plans: () => http.get<PlanVersion[]>('/platform/commercial/plans'),
  tenant: (id: UUID) => http.get<TenantCommercialView>(c(id)),
  usage: (id: UUID, month: string) => http.get<UsageReport>(`${c(id)}/usage`, { params: { month } }),
  assign: (id: UUID, body: AssignSubscription) => http.post<TenantCommercialView>(`${c(id)}/subscriptions`, body),
  grant: (id: UUID, body: GrantEntitlement) => http.post<TenantCommercialView>(`${c(id)}/entitlements`, body),
  endEntitlement: (id: UUID, entitlementId: UUID, validTo: ISODate | null) =>
    http.post<TenantCommercialView>(`${c(id)}/entitlements/${entitlementId}/end`, { validTo }),
  addModule: (id: UUID, body: AddModule) => http.post<TenantCommercialView>(`${c(id)}/modules`, body),
  endModule: (id: UUID, itemId: UUID, lastDay: ISODate | null) =>
    http.post<TenantCommercialView>(`${c(id)}/modules/${itemId}/end`, { lastDay }),
};

export const opsApi = {
  jobSummary: () => http.get<QueueCount[]>('/platform/ops/jobs/summary'),
  deadJobs: (params: { queue?: string; tenantId?: UUID; limit?: number }) =>
    http.get<DeadJob[]>('/platform/ops/jobs/dead', { params }),
  replay: (tenantId: UUID, jobId: UUID, reason: string) =>
    http.post<Resolved>(`/platform/ops/jobs/${tenantId}/${jobId}/replay`, { reason }),
  discard: (tenantId: UUID, jobId: UUID, reason: string) =>
    http.post<Resolved>(`/platform/ops/jobs/${tenantId}/${jobId}/discard`, { reason }),
  maintenance: () => http.post<MaintenanceReport>('/platform/ops/maintenance'),
  identityRealms: () => http.get<RealmSyncReport>('/platform/ops/identity-realms'),
  syncIdentityRealms: (body: { tenantId?: UUID; force?: boolean }) =>
    http.post<RealmSyncReport>('/platform/ops/identity-realms/sync', body),
  toggles: (id: UUID) => http.get<TenantToggles>(`/platform/ops/tenants/${id}/toggles`),
  setRing: (id: UUID, body: { ring: string; reason: string }) =>
    http.put<TenantToggles>(`/platform/ops/tenants/${id}/ring`, body),
  quotas: (id: UUID) => http.get<QuotaView[]>(`/platform/ops/tenants/${id}/quotas`),
  setQuota: (id: UUID, key: string, body: { limit: number | null; reason: string }) =>
    http.put<QuotaView[]>(`/platform/ops/tenants/${id}/quotas/${encodeURIComponent(key)}`, body),
  notices: () => http.get<Notice[]>('/platform/ops/notices'),
  createNotice: (body: NoticeDraft) => http.post<Notice>('/platform/ops/notices', body),
  publishNotice: (id: UUID, body: NoticePublish) => http.post<Notice>(`/platform/ops/notices/${id}/publish`, body),
  cancelNotice: (id: UUID) => http.post<Notice>(`/platform/ops/notices/${id}/cancel`),
  exportBundle: (module: string) => http.get<Bundle>(`/platform/i18n/bundles/${module}`),
  importBundle: (module: string, body: ImportRequest) => http.post<ImportReport>(`/platform/i18n/bundles/${module}`, body),
};
