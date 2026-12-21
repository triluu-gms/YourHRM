import { http, saveBlob, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/*
 * Tenant operations (EP-SAAS-01/10): tenant settings (`TenantSettingsController`, US-SAAS-006), the job monitor,
 * feature toggles, release / maintenance notices, support tickets and the mail sender (`TenantOperationsController`,
 * US-SAAS-071..074, 058), and the legal provenance of a result (`LegalProvenanceController`, US-SAAS-037).
 */

// ------------------------------------------------------------------------------------------------ settings

export const LOCALES = ['vi-VN', 'en-US'] as const;
export const DATE_FORMATS = ['dd/MM/yyyy', 'yyyy-MM-dd', 'MM/dd/yyyy'] as const;
export const NUMBER_FORMATS = ['DOT_COMMA', 'COMMA_DOT', 'SPACE_COMMA'] as const;
export const CURRENCIES = ['VND', 'USD'] as const;

/** `TenantSettingsService.TenantSettings`; `weekStartDay` 1 = Monday … 7 = Sunday. */
export interface TenantSettings {
  defaultLocale: string;
  timeZone: string;
  dateFormat: string;
  numberFormat: string;
  currencyCode: string;
  fiscalYearStartMonth: number;
  weekStartDay: number;
  version: number;
  updatedAt?: ISOInstant | null;
  updatedBy?: UUID | null;
}

// ------------------------------------------------------------------------------------------------ jobs

export const JOB_STATES = ['READY', 'RUNNING', 'DONE', 'FAILED', 'DEAD', 'PAUSED', 'CANCELLED'] as const;

/** `TenantJobService.JobView`; `progress` is the job's raw JSON (e.g. `{"done": 3, "total": 10}`). */
export interface TenantJob {
  id: UUID;
  queue: string;
  jobType: string;
  state: string;
  attempts: number;
  progress?: unknown;
  lastError?: string | null;
  createdAt: ISOInstant;
  notBefore?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  pausedByTenantState: boolean;
  retryable: boolean;
  cancellable: boolean;
}

export interface JobList {
  tenantState?: string | null;
  jobs: TenantJob[];
}

export interface JobFilter {
  queue?: string;
  state?: string;
  jobType?: string;
  limit?: number;
}

// ------------------------------------------------------------------------------------------------ toggles

/** `reason`: RING, DATE, OPT_IN or OFF. */
export interface ToggleView {
  key: string;
  module: string;
  descriptionVi: string;
  descriptionEn: string;
  rings: string[];
  effectiveFrom?: ISODate | null;
  optInAllowed: boolean;
  optedIn: boolean;
  on: boolean;
  reason: string;
  /** BR-SAAS-009: switched off everywhere by the vendor. */
  killed?: boolean;
  userGroups?: string[];
}

export interface TenantToggles {
  tenantId: UUID;
  ring: string;
  ringReason?: string | null;
  toggles: ToggleView[];
}

// ------------------------------------------------------------------------------------------------ notices

/** `ReleaseNoticeStore.Notice`; `kind` RELEASE or MAINTENANCE; `warnings` OUTSIDE_QUIET_HOURS, PAYROLL_PERIOD. */
export interface Notice {
  id: UUID;
  kind: string;
  versionLabel?: string | null;
  titleVi: string;
  titleEn: string;
  bodyVi?: string | null;
  bodyEn?: string | null;
  startsAt?: ISOInstant | null;
  endsAt?: ISOInstant | null;
  status: string;
  warnings?: string[] | null;
  shortNoticeReason?: string | null;
  publishedAt?: ISOInstant | null;
  publishedBy?: UUID | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
}

// ------------------------------------------------------------------------------------------------ support tickets

export const SEVERITIES = ['S1', 'S2', 'S3', 'S4'] as const;
export const TICKET_MODULES = ['saas', 'core', 'hr', 'att', 'pay', 'rec'] as const;
export const TICKET_STATUSES = ['OPEN', 'IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED'] as const;

export interface Ticket {
  tenantId: UUID;
  id: UUID;
  ticketNo: string;
  severity: string;
  moduleCode: string;
  subject: string;
  description: string;
  locale: string;
  context?: Record<string, unknown> | null;
  status: string;
  createdBy?: UUID | null;
  createdAt: ISOInstant;
  firstResponseDueAt: ISOInstant;
  resolutionDueAt: ISOInstant;
  firstResponseAt?: ISOInstant | null;
  resolvedAt?: ISOInstant | null;
  closedAt?: ISOInstant | null;
  assignedOperatorId?: UUID | null;
  updatedAt?: ISOInstant | null;
}

/** `actorType` USER or OPERATOR; `kind` COMMENT, STATUS, … */
export interface TicketEvent {
  id: UUID;
  actorType: string;
  actorId?: UUID | null;
  kind: string;
  statusTo?: string | null;
  body?: string | null;
  createdAt: ISOInstant;
}

export interface TicketView {
  ticket: Ticket;
  firstResponseBreached: boolean;
  resolutionBreached: boolean;
  events: TicketEvent[];
}

export interface NewTicket {
  severity: string;
  moduleCode: string;
  subject: string;
  description: string;
  locale: string;
  context?: Record<string, string>;
}

// ------------------------------------------------------------------------------------------------ mail sender

export interface SenderView {
  displayName?: string | null;
  replyTo?: string | null;
  configured: boolean;
  from: string;
}

// ------------------------------------------------------------------------------------------------ provenance

/** `LegalProvenanceService.UsedValue`; `source` PACK, OVERRIDE or NONE. */
export interface UsedValue {
  key: string;
  valueType?: string | null;
  unit?: string | null;
  source: string;
  value?: unknown;
  statutoryValue?: unknown;
  statutoryFrom?: ISODate | null;
  statutoryTo?: ISODate | null;
  legalRef?: string | null;
  overrideLevel?: string | null;
  overrideId?: UUID | null;
  justification?: string | null;
}

export interface Provenance {
  packVersion: number;
  packId: UUID;
  packTitle?: string | null;
  packPublishedAt?: ISOInstant | null;
  overrideVersion?: number | null;
  overrideStatus?: string | null;
  asOf: ISODate;
  legalEntityId?: UUID | null;
  locationId?: UUID | null;
  values: UsedValue[];
}

export interface ProvenanceQuery {
  packVersion: number;
  overrideVersion?: number | null;
  asOf: ISODate;
  legalEntityId?: UUID | null;
  locationId?: UUID | null;
  keys?: string[];
}

export interface DatedValue {
  id?: UUID | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  value: unknown;
  legalRef?: string | null;
}

export interface ParamOverride {
  id: UUID;
  key: string;
  legalEntityId?: UUID | null;
  locationId?: UUID | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  value: unknown;
  justification?: string | null;
}

export interface KeyHistory {
  key: string;
  definition?: { key: string; valueType?: string; unit?: string | null; descriptionVi?: string; descriptionEn?: string } | null;
  packs: { packVersion: number; status: string; publishedAt?: ISOInstant | null; values: DatedValue[] }[];
  overrides: { overrideVersion: number; status: string; activatedAt?: ISOInstant | null; lines: ParamOverride[] }[];
}

export interface LocationRef {
  id: UUID;
  code: string;
  legalEntityId?: UUID | null;
  current?: { name?: string | null } | null;
}

// ------------------------------------------------------------------------------------------------ client

const provenanceParams = (q: ProvenanceQuery) => ({
  packVersion: q.packVersion,
  overrideVersion: q.overrideVersion ?? undefined,
  asOf: q.asOf,
  legalEntityId: q.legalEntityId ?? undefined,
  locationId: q.locationId ?? undefined,
  keys: q.keys && q.keys.length > 0 ? q.keys : undefined,
});

export const opsApi = {
  settings: () => http.get<TenantSettings>('/saas/tenant/settings'),
  saveSettings: (body: Omit<TenantSettings, 'version' | 'updatedAt' | 'updatedBy'>, version: number) =>
    http.put<TenantSettings>('/saas/tenant/settings', body, { params: { version } }),

  jobs: (f: JobFilter) => http.get<JobList>('/saas/jobs', { params: { ...f } }),
  retryJob: (id: UUID) => http.post<TenantJob>(`/saas/jobs/${id}/retry`),
  cancelJob: (id: UUID) => http.post<TenantJob>(`/saas/jobs/${id}/cancel`),

  toggles: () => http.get<TenantToggles>('/saas/me/toggles'),
  chooseToggle: (key: string, optIn: boolean) => http.put<TenantToggles>(`/saas/me/toggles/${encodeURIComponent(key)}`, { optIn }),

  notices: () => http.get<Notice[]>('/saas/notices'),
  /** Ids of the notices I acknowledged, on every device. */
  acknowledgedNotices: () => http.get<UUID[]>('/saas/notices/acknowledged'),
  acknowledgeNotice: (id: UUID) => http.post<UUID[]>(`/saas/notices/${id}/acknowledge`),

  tickets: (openOnly: boolean) => http.get<TicketView[]>('/saas/support-tickets', { params: { openOnly } }),
  ticket: (id: UUID) => http.get<TicketView>(`/saas/support-tickets/${id}`),
  openTicket: (body: NewTicket) => http.post<TicketView>('/saas/support-tickets', body),
  comment: (id: UUID, body: string) => http.post<TicketView>(`/saas/support-tickets/${id}/comments`, { body }),

  sender: () => http.get<SenderView>('/saas/mail-settings'),
  saveSender: (displayName: string, replyTo?: string | null) => http.put<SenderView>('/saas/mail-settings', { displayName, replyTo }),

  provenance: (q: ProvenanceQuery) => http.get<Provenance>('/saas/legal-parameters/provenance', { params: provenanceParams(q) }),
  provenanceCsv: async (q: ProvenanceQuery) => {
    const { blob, fileName } = await http.download('/saas/legal-parameters/provenance', { params: { ...provenanceParams(q), format: 'csv' } });
    saveBlob(blob, fileName ?? `legal-parameters-pack${q.packVersion}-${q.asOf}.csv`);
  },
  keyHistory: (key: string) => http.get<KeyHistory>(`/saas/legal-parameters/keys/${encodeURIComponent(key)}/history`),
  locations: () => http.get<LocationRef[]>('/core/locations'),
};

/** A parameter value as text: scalars as they are, structured values as JSON. */
export function valueText(v: unknown): string {
  if (v === null || v === undefined) return '';
  if (typeof v === 'string' || typeof v === 'number' || typeof v === 'boolean') return String(v);
  return JSON.stringify(v);
}

/** `{done,total}` / `{percent}` / a number → 0..100, or null when the progress has no measurable shape. */
export function progressPercent(p: unknown): number | null {
  if (typeof p === 'number') return Math.max(0, Math.min(100, p <= 1 ? p * 100 : p));
  if (p && typeof p === 'object') {
    const o = p as Record<string, unknown>;
    if (typeof o.percent === 'number') return Math.max(0, Math.min(100, o.percent));
    const done = o.done ?? o.processed ?? o.current;
    const total = o.total;
    if (typeof done === 'number' && typeof total === 'number' && total > 0) return Math.round((done / total) * 100);
  }
  return null;
}
