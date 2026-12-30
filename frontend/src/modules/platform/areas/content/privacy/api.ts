import { type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';

/**
 * Operator back-office privacy: the breach-incident register with its 72 h clock (BR-SAAS-084, US-SAAS-045) and the
 * platform retention register (US-SAAS-039): `PlatformPrivacyController`.
 */

export type Severity = 'LOW' | 'MEDIUM' | 'HIGH' | 'CRITICAL';
export const SEVERITIES: Severity[] = ['LOW', 'MEDIUM', 'HIGH', 'CRITICAL'];
export type IncidentStatus = 'DETECTED' | 'CONFIRMED' | 'CONTAINED' | 'CLOSED' | 'NOT_A_BREACH';
export const CHECKLIST = [
  'CONTAIN',
  'ASSESS_IMPACT',
  'NOTIFY_TENANTS',
  'NOTIFY_AUTHORITY_A05',
  'NOTIFY_SUBJECTS_IF_REQUIRED',
  'EVIDENCE_PRESERVED',
  'POST_INCIDENT_REVIEW',
] as const;
export const NOTICE_CHANNELS = ['EMAIL', 'PHONE', 'IN_APP'] as const;
export type TransitionAction = 'CONFIRM' | 'CONTAIN' | 'CLOSE' | 'NOT_A_BREACH' | 'AUTHORITY_NOTIFIED';

/** One timeline / evidence entry (`IncidentService.entry`). */
export interface IncidentEntry {
  at: ISOInstant;
  kind: string;
  by?: string;
  note?: string;
  reference?: string;
}

/** `PlatformPrivacyStore.IncidentRow`; checklist maps an item to the instant it was done (null = open). */
export interface IncidentRow {
  id: UUID;
  title: string;
  description?: string | null;
  severity: Severity;
  status: IncidentStatus;
  personalDataBreach: boolean;
  dataCategories: string[];
  affectedSubjectsEstimate?: number | null;
  detectedAt: ISOInstant;
  confirmedAt?: ISOInstant | null;
  containedAt?: ISOInstant | null;
  closedAt?: ISOInstant | null;
  tenantNoticeDueAt?: ISOInstant | null;
  authorityNoticeDueAt?: ISOInstant | null;
  authorityNotifiedAt?: ISOInstant | null;
  authorityReference?: string | null;
  checklist?: Record<string, ISOInstant | null> | null;
  evidence?: IncidentEntry[] | null;
  timeline?: IncidentEntry[] | null;
  reportedBy?: UUID | null;
  version: number;
}

/** `PlatformPrivacyStore.AffectedTenant`. */
export interface AffectedTenant {
  tenantId: UUID;
  tenantName?: string | null;
  noticeDueAt?: ISOInstant | null;
  notifiedAt?: ISOInstant | null;
  noticeChannel?: string | null;
}

/** `IncidentService.Countdown`. */
export interface Countdown {
  authorityNoticeDueAt?: ISOInstant | null;
  authorityHoursLeft: number;
  authorityOverdue: boolean;
  tenantNoticeDueAt?: ISOInstant | null;
  tenantHoursLeft?: number | null;
}

/** `IncidentService.IncidentView`. */
export interface IncidentView {
  incident: IncidentRow;
  tenants: AffectedTenant[];
  countdown: Countdown;
}

/** `IncidentService.Templates` (content `[verify-legal]`). */
export interface NoticeTemplates {
  tenantNoticeVi: string;
  tenantNoticeEn: string;
  authorityNoticeVi: string;
}

/** `IncidentService.ReportIncident`. */
export interface ReportIncident {
  title: string;
  description?: string | null;
  severity: Severity;
  personalDataBreach: boolean;
  dataCategories: string[];
  affectedSubjectsEstimate?: number | null;
  detectedAt?: ISOInstant | null;
  tenantIds: UUID[];
}

/** `RetentionStore.PolicyRow`: periods are ISO-8601 (`P10Y`). */
export interface PolicyRow {
  dataCategory: string;
  retentionPeriod: string;
  legalFloor?: string | null;
  anchorEvent: string;
  action: string;
  global: boolean;
  /** BR-SAAS-082 / D-dev2-12: the retention job applies (not only counts) this category. */
  applyEnabled?: boolean;
}

/** `RetentionAdminService.PolicyRequest`. */
export interface PolicyRequest {
  retentionPeriod: string;
  legalFloor?: string | null;
  anchorEvent: string;
  action: string;
}

export const ANCHORS = ['EMPLOYMENT_END', 'RECORD_DATE', 'LAST_ACTIVITY'] as const;
export const RETENTION_ACTIONS = ['PURGE', 'ANONYMISE', 'CRYPTO_SHRED', 'ARCHIVE'] as const;

const BASE = '/platform/privacy';

export const privacyApi = {
  incidents: () => http.get<IncidentView[]>(`${BASE}/incidents`),
  incident: (id: UUID) => http.get<IncidentView>(`${BASE}/incidents/${id}`),
  report: (body: ReportIncident) => http.post<IncidentView>(`${BASE}/incidents`, body),
  addTenants: (id: UUID, tenantIds: UUID[]) => http.post<IncidentView>(`${BASE}/incidents/${id}/tenants`, { tenantIds }),
  transition: (id: UUID, body: { action: TransitionAction; note?: string | null; authorityReference?: string | null }) =>
    http.post<IncidentView>(`${BASE}/incidents/${id}/transitions`, body),
  note: (id: UUID, kind: 'timeline' | 'evidence' | 'checklist', body: { note?: string | null; reference?: string | null }) =>
    http.post<IncidentView>(`${BASE}/incidents/${id}/${kind}`, body),
  templates: (id: UUID) => http.get<NoticeTemplates>(`${BASE}/incidents/${id}/templates`),
  notifyTenant: (id: UUID, tenantId: UUID, channel: string) => http.post<IncidentView>(`${BASE}/incidents/${id}/notifications`, { tenantId, channel }),
  retention: () => http.get<PolicyRow[]>(`${BASE}/retention-policies`),
  putRetentionApply: (category: string, enabled: boolean, reason: string) =>
    http.put<PolicyRow>(`${BASE}/retention-policies/${encodeURIComponent(category)}/apply`, { enabled, reason }),
  putRetention: (category: string, body: PolicyRequest) => http.put<PolicyRow>(`${BASE}/retention-policies/${encodeURIComponent(category)}`, body),
};

/** "P10Y6M" → { years: 10, months: 6 } and back, for the period inputs. */
export function parsePeriod(p: string | null | undefined): { years: number; months: number; days: number } | null {
  if (!p) return null;
  const m = /^P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)D)?$/.exec(p);
  if (!m) return null;
  return { years: Number(m[1] ?? 0), months: Number(m[2] ?? 0), days: Number(m[3] ?? 0) };
}

export function toPeriod(years?: number | null, months?: number | null): string | null {
  const y = years ?? 0;
  const mo = months ?? 0;
  if (y <= 0 && mo <= 0) return null;
  return `P${y > 0 ? `${y}Y` : ''}${mo > 0 ? `${mo}M` : ''}`;
}
