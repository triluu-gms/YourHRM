import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** `audit.audit_event.channel` (`AuditQueryService` accepts these). */
export const CHANNELS = ['UI', 'API', 'IMPORT', 'SYSTEM'] as const;
export type Channel = (typeof CHANNELS)[number];

/** Value shown instead of a P2 / P3 column value without `core.audit.view_sensitive` (`AuditQueryService.MASKED`). */
export const MASKED = '<masked>';
/** Encrypted columns are only ever recorded as changed (`audit.tg_row_audit`). */
export const ENCRYPTED_CHANGED = '<encrypted:changed>';

/** `AuditQueryService.AuditEventView`. `change` is the masked diff (`{col: {old, new}}`) or the action's details. */
export interface AuditEvent {
  id: UUID;
  occurredAt: ISOInstant;
  occurredAtLocal?: string | null;
  actorType: string;
  actorId?: UUID | null;
  actorLogin?: string | null;
  onBehalfOfId?: UUID | null;
  operatorId?: UUID | null;
  supportGrantId?: UUID | null;
  action: string;
  module?: string | null;
  objectType?: string | null;
  objectId?: UUID | null;
  legalEntityId?: UUID | null;
  channel?: string | null;
  clientIp?: string | null;
  userAgent?: string | null;
  correlationId?: string | null;
  requestId?: string | null;
  purpose?: string | null;
  sensitiveRead: boolean;
  chainSeq?: number | null;
  change: Record<string, unknown>;
  masked: boolean;
}

/** `AuditQueryService.Page`: no total, `hasMore` drives the pager. */
export interface AuditPage {
  items: AuditEvent[];
  page: number;
  size: number;
  hasMore: boolean;
  from: ISOInstant;
  to: ISOInstant;
}

/** `AuditQueryService.Facets`: the filter choices seen in the period. */
export interface AuditFacets {
  modules: { module: string; objectTypes: string[] }[];
  actions: string[];
  from: ISOInstant;
  to: ISOInstant;
}

/** The screen's filters; dates are business dates (Asia/Ho_Chi_Minh), `to` inclusive. */
export interface AuditFilter {
  from?: ISODate;
  to?: ISODate;
  userId?: UUID;
  module?: string;
  objectType?: string;
  objectId?: UUID;
  action?: string;
  channel?: Channel;
  clientIp?: string;
  correlationId?: string;
  security?: boolean;
}

/** `ReportService.ReportForm` of the SaaS catalogue, only what the export needs. */
export interface ReportForm {
  report: { code: string };
  parameters: { name: string }[];
  canExport: boolean;
}

/** The audit log report Core registers in the SaaS report catalogue (`AuditReportProvider.CODE`). */
export const AUDIT_REPORT = 'core.audit_log';

export type ExportFormat = 'xlsx' | 'csv';

export type QueryParams = Record<string, string | number | boolean | undefined>;

export const auditApi = {
  search: (params: QueryParams) => http.get<AuditPage>('/core/audit/events', { params }),
  facets: (params: { from?: ISOInstant; to?: ISOInstant }) => http.get<AuditFacets>('/core/audit/facets', { params }),
  /** The report's form: tells whether the caller may download it (`canExport`); 404 = not in their catalogue. */
  reportForm: () => http.get<ReportForm>(`/saas/reports/${AUDIT_REPORT}`),
  /** BR-SAAS-046 export of the audit report: the framework masks as on screen and audits the export itself. */
  export: (parameters: Record<string, string | boolean>, format: ExportFormat, lang: 'vi' | 'en') =>
    http.download(`/saas/reports/${AUDIT_REPORT}/export`, { method: 'POST', body: { parameters, format, lang } }),
};

// ------------------------------------------------------------------------------------------------ chain verification

/** `AuditChainVerifier.Break.kind`: a missing sequence, a broken hash link, or a row whose content changed. */
export const BREAK_KINDS = ['GAP', 'LINK', 'CONTENT'] as const;
export type BreakKind = (typeof BREAK_KINDS)[number];

/** A daily anchor (`audit.chain_anchor`) that no longer matches the chain. */
export const ANCHOR_REASONS = ['MISSING_ROW', 'HASH_MISMATCH'] as const;
export type AnchorReason = (typeof ANCHOR_REASONS)[number];

/** A WORM copy of a daily anchor that is missing or differs. */
export const WORM_REASONS = ['WORM_MISSING', 'WORM_CONTENT'] as const;
export type WormReason = (typeof WORM_REASONS)[number];

export interface ChainBreak {
  seq: number;
  kind: BreakKind | string;
  toSeq?: number | null;
}

/** An anchor or WORM issue: the anchored day, its last sequence and why it does not match. */
export interface AnchorIssue {
  date: ISODate;
  lastSeq: number;
  reason: AnchorReason | WormReason | string;
}

/** One stored chain verification report (BR-CORE-094); notifications deep-link to its detail. */
export interface VerificationView {
  id: UUID;
  trigger: 'SCHEDULED' | 'MANUAL' | string;
  mode: 'FULL' | 'INCREMENTAL' | string;
  startedAt: ISOInstant;
  finishedAt?: ISOInstant | null;
  fromSeq?: number | null;
  toSeq?: number | null;
  lastSealedSeq?: number | null;
  unsealedCount?: number | null;
  breaks: ChainBreak[];
  anchorsChecked: number;
  anchorMismatches: AnchorIssue[];
  wormChecked: number;
  wormMismatches: AnchorIssue[];
  intact: boolean;
  requestedBy?: UUID | null;
}

/** `AuditQueryService.ChainStatus`: the result of an on-demand verification; `reportId` names the stored report. */
export interface ChainStatus {
  reportId?: UUID | null;
  intact: boolean;
  breaks: ChainBreak[];
  lastSealedSeq?: number;
  unsealedCount?: number;
}

export const chainApi = {
  verifications: (params: { intact?: boolean; limit?: number }) =>
    http.get<VerificationView[]>('/core/audit/chain/verifications', { params }),
  verification: (id: UUID) => http.get<VerificationView>(`/core/audit/chain/verifications/${id}`),
  /** Runs a verification now and stores its report (the run itself is audited). */
  verify: () => http.post<ChainStatus>('/core/audit/chain/verify'),
};

// ------------------------------------------------------------------------------------------------ audit retention

/** Retention categories of the audit log. */
export const RETENTION_CATEGORIES = ['SECURITY', 'PAYROLL_ACCOUNTING', 'GENERAL'] as const;
export type RetentionCategory = (typeof RETENTION_CATEGORIES)[number];

/**
 * A retention policy: the legal floor comes from the legal parameter pack and the tenant may only keep longer.
 * `resolved = false` (no floor in the pack) means nothing of this category is purged.
 */
export interface RetentionPolicy {
  category: RetentionCategory | string;
  floorKey: string;
  floorYears: number | null;
  floorPackVersion?: string | null;
  tenantYears: number | null;
  effectiveYears: number | null;
  resolved: boolean;
  descriptionVi?: string | null;
  descriptionEn?: string | null;
  updatedAt?: ISOInstant | null;
  updatedBy?: UUID | null;
}

/** One dropped monthly partition of the audit log. */
export interface PurgeLogEntry {
  id: UUID;
  partitionName: string;
  periodFrom: ISODate;
  periodTo: ISODate;
  eventCount: number;
  minSeq?: number | null;
  maxSeq?: number | null;
  categories: Record<string, unknown>;
  purgedAt: ISOInstant;
}

export const auditRetentionApi = {
  policies: () => http.get<RetentionPolicy[]>('/core/audit/retention'),
  update: (category: string, years: number) =>
    http.put<RetentionPolicy>(`/core/audit/retention/${category}`, { years }),
  purges: () => http.get<PurgeLogEntry[]>('/core/audit/retention/purges'),
};
