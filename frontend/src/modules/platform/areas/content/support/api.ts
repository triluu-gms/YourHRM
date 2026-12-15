import { type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';

/**
 * Support access, operator side (BR-SAAS-033/036, US-SAAS-016): `PlatformSupportController`; and the operator
 * support desk (US-SAAS-074): `PlatformSupportDeskController`.
 */

export type GrantStatus = 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'ACTIVE' | 'EXPIRED' | 'REVOKED';
export const GRANT_STATUSES: GrantStatus[] = ['REQUESTED', 'APPROVED', 'REJECTED', 'ACTIVE', 'EXPIRED', 'REVOKED'];
/** Module codes a grant opens (`SupportGrantService.MODULES`). */
export const GRANT_MODULES = ['core', 'ppl', 'att', 'pay', 'rec', 'saas'] as const;
export const ACCESS_MODES = ['READ', 'READ_WRITE'] as const;
/** BR-SAAS-033: a grant lasts at most 72 hours. */
export const MAX_GRANT_HOURS = 72;
/** BR-SAAS-036: a break-glass access lasts at most 4 hours. */
export const MAX_BREAK_GLASS_HOURS = 4;

/** `SupportGrantService.GrantRequest`. */
export interface GrantRequest {
  tenantId: UUID;
  ticketRef: string;
  modules: string[];
  accessMode: string;
  includesSensitive: boolean;
  hours: number;
  reason: string;
  /** BR-SAAS-035: ask the tenant to allow "view as user" in this grant. */
  allowsImpersonation?: boolean;
}

/** `ImpersonationService.SessionView`. */
export interface ImpersonationView {
  id: UUID;
  tenantId: UUID;
  supportGrantId: UUID;
  impersonatedUserId: UUID;
  userName?: string | null;
  reason: string;
  readWrite: boolean;
  startedAt: ISOInstant;
  endedAt?: ISOInstant | null;
  endReason?: string | null;
}

/** `ImpersonationService.StartRequest`. */
export interface ImpersonationStart {
  userAccountId: UUID;
  reason: string;
  readWrite: boolean;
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
  reason: string;
  requestedHours: number;
  status: GrantStatus;
  decidedBy?: UUID | null;
  decidedAt?: ISOInstant | null;
  decisionNote?: string | null;
  validFrom?: ISOInstant | null;
  validTo?: ISOInstant | null;
  workflowInstanceId?: UUID | null;
  firstUsedAt?: ISOInstant | null;
  endedAt?: ISOInstant | null;
  endReason?: string | null;
  sessionSummary?: Record<string, unknown> | null;
  createdAt: ISOInstant;
  allowsImpersonation?: boolean;
}

/** A grant the operator may still close: a request is withdrawn, an approved / active grant ended early. */
export const isOpenGrant = (g: GrantView) => !g.endedAt && (g.status === 'REQUESTED' || g.status === 'APPROVED' || g.status === 'ACTIVE');

/** `OperatorAccessLogService.BreakGlass`. */
export interface BreakGlass {
  tenantIds: UUID[];
  incidentRef: string;
  reason: string;
  secondApproverId: UUID;
  secondApproverName?: string | null;
  startedAt: ISOInstant;
  endedAt: ISOInstant;
  actionsTaken?: string | null;
}

/** BR-SAAS-036 automated break-glass: `BreakGlassService.BreakGlassRequest`. */
export interface BreakGlassRequestBody {
  tenantIds: UUID[];
  incidentRef: string;
  reason: string;
  accessMode: string;
  includesSensitive: boolean;
  hours: number;
}

export type BreakGlassStatus = 'REQUESTED' | 'APPROVED' | 'REJECTED' | 'CANCELLED' | 'ENDED' | 'EXPIRED';
export const BREAK_GLASS_STATUSES: BreakGlassStatus[] = ['REQUESTED', 'APPROVED', 'REJECTED', 'CANCELLED', 'ENDED', 'EXPIRED'];

/** `BreakGlassStore.AccessRow`: the access opened in one tenant. */
export interface BreakGlassTenantAccess {
  tenantId: UUID;
  requestId: UUID;
  status: 'OPEN' | 'ENDED';
  validFrom: ISOInstant;
  validTo: ISOInstant;
  firstUsedAt?: ISOInstant | null;
  notifyDueAt: ISOInstant;
  notifiedAt?: ISOInstant | null;
  endReason?: string | null;
}

/** `BreakGlassService.RequestView`. */
export interface BreakGlassView {
  id: UUID;
  incidentRef: string;
  reason: string;
  tenantIds: UUID[];
  accessMode: string;
  includesSensitive: boolean;
  requestedHours: number;
  requestedBy: UUID;
  requestedByName: string;
  status: BreakGlassStatus;
  decidedBy?: UUID | null;
  decidedByName?: string | null;
  decidedAt?: ISOInstant | null;
  decisionNote?: string | null;
  validFrom?: ISOInstant | null;
  validTo?: ISOInstant | null;
  endedAt?: ISOInstant | null;
  endReason?: string | null;
  createdAt: ISOInstant;
  tenants: BreakGlassTenantAccess[];
  /** D-dev3-04: no SECURITY_OFFICER took part, one reviews it within 24 h. */
  securityReviewRequired?: boolean;
  securityReviewDueAt?: ISOInstant | null;
  reviewedAt?: ISOInstant | null;
  reviewedBy?: UUID | null;
  reviewedByName?: string | null;
  reviewNote?: string | null;
  reviewOverdue?: boolean;
}

/** What the signed-in operator may do with a request (the backend enforces the same: two persons, parties only). */
export function breakGlassActions(r: BreakGlassView, operatorId: UUID | undefined, securityOfficer = false) {
  const mine = !!operatorId && r.requestedBy.toLowerCase() === operatorId.toLowerCase();
  const decidedByMe = !!operatorId && !!r.decidedBy && r.decidedBy.toLowerCase() === operatorId.toLowerCase();
  return {
    decide: r.status === 'REQUESTED' && !mine,
    cancel: r.status === 'REQUESTED' && mine,
    end: r.status === 'APPROVED' && (mine || decidedByMe),
    // D-dev3-04: an independent SECURITY_OFFICER (neither party) reviews afterwards
    review: !!r.securityReviewRequired && !r.reviewedAt && securityOfficer && !mine && !decidedByMe,
  };
}

/** `OperatorAccessLogService.Entry`. */
export interface AccessEntry {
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
  tenantId: UUID;
}

export type TicketStatus = 'OPEN' | 'IN_PROGRESS' | 'WAITING_CUSTOMER' | 'RESOLVED' | 'CLOSED';
/** Statuses an operator may set (`SupportTicketService.OPERATOR_STATUSES`). */
export const OPERATOR_TICKET_STATUSES: TicketStatus[] = ['IN_PROGRESS', 'WAITING_CUSTOMER', 'RESOLVED', 'CLOSED'];

/** `SupportTicketStore.Ticket`; `context` is the raw JSON the client sent (page, app version, browser). */
export interface Ticket {
  tenantId: UUID;
  id: UUID;
  ticketNo: string;
  severity: 'S1' | 'S2' | 'S3' | 'S4';
  moduleCode: string;
  subject: string;
  description: string;
  locale: string;
  context?: Record<string, unknown> | null;
  status: TicketStatus;
  createdBy: UUID;
  createdAt: ISOInstant;
  firstResponseDueAt?: ISOInstant | null;
  resolutionDueAt?: ISOInstant | null;
  firstResponseAt?: ISOInstant | null;
  resolvedAt?: ISOInstant | null;
  closedAt?: ISOInstant | null;
  assignedOperatorId?: UUID | null;
  updatedAt: ISOInstant;
}

/** `SupportTicketStore.Event`. */
export interface TicketEvent {
  id: UUID;
  actorType: 'USER' | 'OPERATOR';
  actorId?: UUID | null;
  kind: 'COMMENT' | 'STATUS' | string;
  statusTo?: string | null;
  body?: string | null;
  createdAt: ISOInstant;
}

/** `SupportTicketService.TicketView`. */
export interface TicketView {
  ticket: Ticket;
  firstResponseBreached: boolean;
  resolutionBreached: boolean;
  events: TicketEvent[];
}

/** `SupportTicketService.StatusChange`. */
export interface StatusChange {
  status?: TicketStatus | null;
  comment?: string | null;
}

export const supportApi = {
  requestGrant: (body: GrantRequest) => http.post<GrantView>('/platform/support/grants', body),
  myGrants: (params: { tenantId?: UUID; status?: string }) => http.get<GrantView[]>('/platform/support/grants', { params }),
  grant: (tenantId: UUID, id: UUID) => http.get<GrantView>(`/platform/support/grants/${tenantId}/${id}`),
  endGrant: (tenantId: UUID, id: UUID) => http.post<GrantView>(`/platform/support/grants/${tenantId}/${id}/end`),
  impersonations: (tenantId: UUID, id: UUID) => http.get<ImpersonationView[]>(`/platform/support/grants/${tenantId}/${id}/impersonation`),
  startImpersonation: (tenantId: UUID, id: UUID, body: ImpersonationStart) =>
    http.post<ImpersonationView>(`/platform/support/grants/${tenantId}/${id}/impersonation`, body),
  endImpersonation: (tenantId: UUID, id: UUID) => http.post<ImpersonationView>(`/platform/support/grants/${tenantId}/${id}/impersonation/end`),
  breakGlass: (body: BreakGlass) => http.post<AccessEntry[]>('/platform/support/break-glass', body),
  breakGlassRequests: (status?: string) => http.get<BreakGlassView[]>('/platform/support/break-glass/requests', { params: { status } }),
  requestBreakGlass: (body: BreakGlassRequestBody) => http.post<BreakGlassView>('/platform/support/break-glass/requests', body),
  decideBreakGlass: (id: UUID, action: 'approve' | 'reject', note?: string) =>
    http.post<BreakGlassView>(`/platform/support/break-glass/requests/${id}/${action}`, { note: note || null }),
  cancelBreakGlass: (id: UUID) => http.post<BreakGlassView>(`/platform/support/break-glass/requests/${id}/cancel`),
  endBreakGlass: (id: UUID) => http.post<BreakGlassView>(`/platform/support/break-glass/requests/${id}/end`),
  reviewBreakGlass: (id: UUID, note: string) => http.post<BreakGlassView>(`/platform/support/break-glass/requests/${id}/review`, { note }),
  tickets: (params: { openOnly: boolean; tenantId?: UUID }) => http.get<TicketView[]>('/platform/support/tickets', { params }),
  ticket: (tenantId: UUID, id: UUID) => http.get<TicketView>(`/platform/support/tickets/${tenantId}/${id}`),
  respond: (tenantId: UUID, id: UUID, body: StatusChange) => http.post<TicketView>(`/platform/support/tickets/${tenantId}/${id}/respond`, body),
};

/** Time left to a due instant (negative = overdue), in minutes. */
export function minutesLeft(due: ISOInstant | null | undefined, now = Date.now()): number | null {
  if (!due) return null;
  return Math.round((new Date(due).getTime() - now) / 60_000);
}
