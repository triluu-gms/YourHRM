import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Tenant data lifecycle, tenant side (Phase 2): offboarding and the full tenant export (`OffboardingController`,
 * BR-SAAS-018), legal holds (`LegalHoldController`), the retention job (`RetentionRunController`, BR-SAAS-082) and sandboxes
 * (`SandboxController`, BR-SAAS-031).
 * Types restate the backend records 1:1.
 */

export const EXPORT_STATUSES = ['REQUESTED', 'RUNNING', 'READY', 'FAILED', 'EXPIRED'] as const;

/** `LifecycleStore.ExportRow`. */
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
  objectKey?: string | null;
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
}

/** `OffboardingController.Overview`: `owner` = the caller is the Tenant Owner. */
export interface Offboarding {
  state: string;
  purgeDueAt?: ISOInstant | null;
  purgedAt?: ISOInstant | null;
  owner: boolean;
  exports: TenantExport[];
}

/** `TenantExportService.Link`: signed URL valid a few minutes. */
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
  scope: 'TENANT' | 'CATEGORY' | 'SUBJECT' | string;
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

export interface HoldRequest {
  scope: 'CATEGORY' | 'SUBJECT';
  dataCategory?: string | null;
  subjectType?: string | null;
  subjectId?: UUID | null;
  reason: string;
  reference?: string | null;
}

/** `RetentionRunStore.Run`. */
export interface RetentionRun {
  id: UUID;
  dryRun: boolean;
  triggerType: string;
  requestedBy?: UUID | null;
  asOf: ISODate;
  status: string;
  startedAt: ISOInstant;
  finishedAt?: ISOInstant | null;
  eligible: number;
  applied: number;
  held: number;
  error?: string | null;
}

/** `RetentionRunStore.Item`: one category of a run (counts only). */
export interface RetentionRunItem {
  id: UUID;
  dataCategory: string;
  module?: string | null;
  action: string;
  anchorEvent: string;
  retentionPeriod: string;
  cutoff: ISODate;
  outcome: string;
  eligible: number;
  applied: number;
  held: number;
  detail?: string | null;
}

export interface RetentionRunView {
  run: RetentionRun;
  items: RetentionRunItem[];
}

export const SANDBOX_STATUSES = ['REQUESTED', 'PROVISIONING', 'READY', 'FAILED', 'EXPIRED'] as const;

/** `SandboxStore.SandboxRow` (BR-SAAS-031); `copied` / `skipped` are JSON objects as text (table -> rows / why). */
export interface Sandbox {
  id: UUID;
  tenantId: UUID;
  sandboxTenantId?: UUID | null;
  sandboxSlug?: string | null;
  status: string;
  maskPii: boolean;
  reason?: string | null;
  requestedBy?: UUID | null;
  requestedByOperator?: UUID | null;
  requestedAt: ISOInstant;
  startedAt?: ISOInstant | null;
  completedAt?: ISOInstant | null;
  expiresAt?: ISOInstant | null;
  attempts: number;
  copied?: string | null;
  skipped?: string | null;
  error?: string | null;
  /** D-dev2-18: personal-data columns copied unmasked (`table.column` -> why); null when masking was off. */
  unmasked?: string | null;
}

export interface SandboxRequest {
  maskPii: boolean;
  reason: string;
}

/** Parses a `copied` / `skipped` report; an unreadable one is empty. */
export function sandboxReport<V>(text?: string | null): Record<string, V> {
  if (!text) return {};
  try {
    return JSON.parse(text) as Record<string, V>;
  } catch {
    return {};
  }
}

export const lifecycleApi = {
  offboarding: () => http.get<Offboarding>('/saas/offboarding'),
  requestExport: (reason?: string) => http.post<TenantExport>('/saas/offboarding/exports', { reason: reason ?? null }),
  exportLink: (id: UUID) => http.get<ExportDownload>(`/saas/offboarding/exports/${id}/link`),
  exportPassphrase: (id: UUID) => http.get<ExportPassphrase>(`/saas/offboarding/exports/${id}/passphrase`),

  holds: (activeOnly = false) => http.get<LegalHold[]>('/saas/privacy/legal-holds', { params: { activeOnly } }),
  placeHold: (body: HoldRequest) => http.post<LegalHold>('/saas/privacy/legal-holds', body),
  releaseHold: (id: UUID, reason: string) => http.post<LegalHold>(`/saas/privacy/legal-holds/${id}/release`, { reason }),

  retentionRuns: () => http.get<RetentionRun[]>('/saas/privacy/retention-runs'),
  retentionRun: (id: UUID) => http.get<RetentionRunView>(`/saas/privacy/retention-runs/${id}`),
  startRetentionRun: (dryRun: boolean) => http.post<RetentionRunView>('/saas/privacy/retention-runs', { dryRun }),

  sandboxes: () => http.get<Sandbox[]>('/saas/sandboxes'),
  requestSandbox: (body: SandboxRequest) => http.post<Sandbox>('/saas/sandboxes', body),
};
