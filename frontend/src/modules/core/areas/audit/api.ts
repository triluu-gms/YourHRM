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
