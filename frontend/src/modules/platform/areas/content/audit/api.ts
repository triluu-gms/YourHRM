import { type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';
import type { AccessEntry } from '../support/api';

/** Platform audit chain and the cross-tenant operator access report (BR-SAAS-085, US-SAAS-020): `PlatformAuditController`. */

/** `PlatformAudit.EventView`. */
export interface PlatformEvent {
  id: UUID;
  occurredAt: ISOInstant;
  actorType: string;
  actorId?: UUID | null;
  tenantId?: UUID | null;
  action: string;
  detail?: Record<string, unknown> | null;
  clientIp?: string | null;
  chainSeq?: number | null;
  sealedAt?: ISOInstant | null;
}

/** `PlatformAudit.Verification`: `firstBroken` null = intact up to `lastSeq`. */
export interface ChainVerification {
  lastSeq: number;
  firstBroken?: number | null;
  unsealed: number;
}

export interface EventFilter {
  from?: ISOInstant;
  to?: ISOInstant;
  actorId?: UUID;
  tenantId?: UUID;
  action?: string;
  limit?: number;
}

export interface AccessFilter {
  from?: ISOInstant;
  to?: ISOInstant;
  operatorId?: UUID;
  tenantId?: UUID;
  action?: string;
  limit?: number;
}

export const auditApi = {
  events: (f: EventFilter) => http.get<PlatformEvent[]>('/platform/audit/events', { params: { ...f } }),
  verify: () => http.get<ChainVerification>('/platform/audit/verify'),
  operatorAccess: (f: AccessFilter) => http.get<AccessEntry[]>('/platform/audit/operator-access', { params: { ...f } }),
};
