import type { ISOInstant, UUID } from '@/shared/api';
import { platformHttp as http } from '../session';

/**
 * Tenant data lifecycle in the back-office (`PlatformDataLifecycleController`; P8, BR-SAAS-018/019/082): full
 * exports, retention days, legal holds (TENANT holds stop the purge), the data footprint and the two-operator purge.
 */

/** `LifecycleStore.TenantDates`. */
export interface TenantDates {
  id: UUID;
  slug: string;
  state: string;
  terminatedAt?: ISOInstant | null;
  purgeDueAt?: ISOInstant | null;
  purgedAt?: ISOInstant | null;
  retentionDays?: number | null;
  stateChangedAt?: ISOInstant | null;
}

/** `LifecycleStore.RowCount`. */
export interface RowCount {
  table: string;
  rows: number;
  exportable: boolean;
  purgeable: boolean;
  purgeLevel: number;
}

/** `TenantPurgeService.Footprint`. */
export interface Footprint {
  tenant: TenantDates;
  purgeWindowOpen: boolean;
  legalHold: boolean;
  tables: RowCount[];
  purgeableRows: number;
  retainedRows: number;
}

/** `LifecycleStore.PurgeRun`: `plan` / `deleted` / `certificate` are JSON text. */
export interface PurgeRun {
  id: UUID;
  tenantId: UUID;
  status: string;
  reason: string;
  plannedBy: UUID;
  plannedAt: ISOInstant;
  approvedBy?: UUID | null;
  approvedAt?: ISOInstant | null;
  startedAt?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  plan?: string | null;
  deleted?: string | null;
  totalDeleted: number;
  objectsDeleted?: number | null;
  identityStatus?: string | null;
  keysDestroyed?: number | null;
  certificate?: string | null;
  certificateSha256?: string | null;
  error?: string | null;
  /** Change ticket of the purge window, given at approval (D-dev2-11). */
  windowTicket?: string | null;
}

/** `LifecycleStore.ExportRow` (restated: modules never import each other). */
export interface TenantExport {
  id: UUID;
  tenantId: UUID;
  triggerType: string;
  status: string;
  requestedByUser?: UUID | null;
  requestedByOperator?: UUID | null;
  reason?: string | null;
  requestedAt: ISOInstant;
  dueAt: ISOInstant;
  startedAt?: ISOInstant | null;
  completedAt?: ISOInstant | null;
  attempts: number;
  formatVersion?: string | null;
  fileName?: string | null;
  sha256?: string | null;
  sizeBytes?: number | null;
  tableCount?: number | null;
  rowCount?: number | null;
  documentCount?: number | null;
  expiresAt?: ISOInstant | null;
  downloadCount: number;
  lastDownloadedAt?: ISOInstant | null;
  error?: string | null;
  hasPassphrase: boolean;
  /** BR-SAAS-018: no encrypted / pii:P3 column left out (null until READY). */
  complete?: boolean | null;
  /** `schema.table.column` left out of the archive (no module contributor). */
  omittedColumns?: string[] | null;
  decryptedColumns?: string[] | null;
  /** SAAS-P2C-01/02: left out by design, with the closed reason; not counted as omitted. */
  excludedColumns?: { column: string; reason: ExclusionReason }[] | null;
}

/** `TenantExportExclusion`: why a column is left out of the tenant export by design (closed list). */
export type ExclusionReason = 'BLIND_INDEX' | 'SUBJECT_SECRET' | 'SECURITY_SECRET' | 'TRANSIENT_STAGING';

/** `TenantExportCoverage.Report`: which protected columns the module contributors supply. */
export interface ExportCoverage {
  tables: number;
  protectedColumns: number;
  contributedColumns: number;
  omittedColumns: number;
  /** Columns excluded by design (not part of protectedColumns). */
  excludedColumns?: number;
  complete: boolean;
  contributors: string[];
  coverage: {
    table: string;
    hasId: boolean;
    columns: { name: string; type: string; piiClass?: string | null; contributor?: string | null }[];
    /** `declaredBy` = the declaring class, or `platform` for every `*_bidx`. */
    excluded?: { name: string; type: string; piiClass?: string | null; reason: ExclusionReason; declaredBy: string }[];
  }[];
  problems: { contributor: string; table: string; column?: string | null; problem: string }[];
}

export interface ExportDownload {
  url: string;
  fileName: string;
  sha256?: string | null;
  linkExpiresAt: ISOInstant;
  exportExpiresAt?: ISOInstant | null;
  decryptCommand: string;
}

export interface ExportPassphrase {
  exportId: UUID;
  passphrase: string;
  decryptCommand: string;
}

/** `LifecycleStore.Hold`. */
export interface LegalHold {
  id: UUID;
  tenantId: UUID;
  scope: string;
  dataCategory?: string | null;
  subjectType?: string | null;
  subjectId?: UUID | null;
  reason: string;
  reference?: string | null;
  placedByType: string;
  placedBy?: UUID | null;
  placedAt: ISOInstant;
  releasedAt?: ISOInstant | null;
  releasedBy?: UUID | null;
  releaseReason?: string | null;
}

export interface OperatorHoldRequest {
  scope: 'TENANT' | 'CATEGORY' | 'SUBJECT';
  dataCategory?: string | null;
  subjectType?: string | null;
  subjectId?: UUID | null;
  reason: string;
  reference?: string | null;
}

const P = '/platform';

/** `SandboxStore.SandboxRow` (BR-SAAS-031); `copied` / `skipped` are JSON objects as text (table -> rows / why). */
export interface Sandbox {
  id: UUID;
  tenantId: UUID;
  sandboxTenantId?: UUID | null;
  sandboxSlug?: string | null;
  status: string;
  maskPii: boolean;
  reason?: string | null;
  requestedAt: string;
  completedAt?: string | null;
  expiresAt?: string | null;
  attempts: number;
  copied?: string | null;
  skipped?: string | null;
  error?: string | null;
}

export const lifecycleApi = {
  exportCoverage: () => http.get<ExportCoverage>(`${P}/tenant-exports/coverage`),
  allExports: (status?: string) => http.get<TenantExport[]>(`${P}/tenant-exports`, { params: { status } }),
  exports: (tenantId: UUID) => http.get<TenantExport[]>(`${P}/tenants/${tenantId}/exports`),
  requestExport: (tenantId: UUID, reason: string) => http.post<TenantExport>(`${P}/tenants/${tenantId}/exports`, { reason }),
  link: (tenantId: UUID, exportId: UUID, reason: string) =>
    http.post<ExportDownload>(`${P}/tenants/${tenantId}/exports/${exportId}/link`, { reason }),
  passphrase: (tenantId: UUID, exportId: UUID, reason: string) =>
    http.post<ExportPassphrase>(`${P}/tenants/${tenantId}/exports/${exportId}/passphrase`, { reason }),

  setRetention: (tenantId: UUID, retentionDays: number | null) =>
    http.put<TenantDates>(`${P}/tenants/${tenantId}/retention`, { retentionDays }),
  holds: (tenantId: UUID) => http.get<LegalHold[]>(`${P}/tenants/${tenantId}/legal-holds`),
  placeHold: (tenantId: UUID, body: OperatorHoldRequest) => http.post<LegalHold>(`${P}/tenants/${tenantId}/legal-holds`, body),
  releaseHold: (tenantId: UUID, holdId: UUID, reason: string) =>
    http.post<LegalHold>(`${P}/tenants/${tenantId}/legal-holds/${holdId}/release`, { reason }),

  footprint: (tenantId: UUID) => http.get<Footprint>(`${P}/tenants/${tenantId}/data-footprint`),
  allRuns: () => http.get<PurgeRun[]>(`${P}/purge-runs`),
  runs: (tenantId: UUID) => http.get<PurgeRun[]>(`${P}/tenants/${tenantId}/purge-runs`),
  plan: (tenantId: UUID, reason: string) => http.post<PurgeRun>(`${P}/tenants/${tenantId}/purge-runs`, { reason }),
  approve: (tenantId: UUID, runId: UUID, ticket: string) =>
    http.post<PurgeRun>(`${P}/tenants/${tenantId}/purge-runs/${runId}/approve`, { ticket }),
  cancel: (tenantId: UUID, runId: UUID, reason: string) =>
    http.post<PurgeRun>(`${P}/tenants/${tenantId}/purge-runs/${runId}/cancel`, { reason }),
  runJobs: () => http.post<Record<string, number>>(`${P}/ops/lifecycle/run`),

  sandboxes: () => http.get<Sandbox[]>(`${P}/sandboxes`),
  endSandbox: (tenantId: UUID, id: UUID, reason: string) => http.post<Sandbox>(`${P}/sandboxes/${tenantId}/${id}/end`, { reason }),
};
