import type { ISODate, ISOInstant, UUID } from '@/shared/api';
import { platformHttp as http } from '../console/session';

/** Operator API of the governance slice; types restate the backend records 1:1. */

// ------------------------------------------------------------------------------------- feature flags (BR-SAAS-009)

export interface FlagTarget {
  tenantId: UUID;
  flagKey: string;
  target: { enabled: boolean; userGroups: string[]; reason: string };
  updatedAt: ISOInstant;
  updatedBy?: UUID | null;
}

export interface FlagView {
  key: string;
  module: string;
  descriptionVi: string;
  descriptionEn: string;
  enabledGlobally: boolean;
  rings: string[];
  plans: string[];
  effectiveFrom?: ISODate | null;
  optIn: boolean;
  rolloutPercent: number;
  killed: boolean;
  killReason?: string | null;
  source: 'CONFIG' | 'DATABASE';
  status: 'ACTIVE' | 'ARCHIVED';
  version?: number | null;
  targets: FlagTarget[];
  /** D-dev3-02: an operator row replaces the configured toggle of the same key. */
  overridesConfig?: boolean;
  /** D-dev3-01: per tenant, rule user groups (role codes) no user of that tenant holds. */
  unmatchedGroups?: Record<UUID, string[]>;
}

export interface FlagChange {
  key: string;
  module?: string;
  descriptionVi?: string;
  descriptionEn?: string;
  enabledGlobally?: boolean;
  rings?: string[];
  plans?: string[];
  effectiveFrom?: ISODate | null;
  optIn?: boolean;
  rolloutPercent?: number;
  status?: string;
  version?: number | null;
  reason: string;
}

export interface TargetChange {
  enabled: boolean;
  userGroups: string[];
  reason: string;
}

export const FLAG_MODULES = ['saas', 'core', 'ppl', 'att', 'pay', 'rec'] as const;
export const RINGS = ['PILOT', 'EARLY', 'GENERAL'] as const;

const f = (key: string) => `/platform/ops/flags/${encodeURIComponent(key)}`;

export const flagsApi = {
  list: () => http.get<FlagView[]>('/platform/ops/flags'),
  save: (body: FlagChange) => http.put<FlagView>('/platform/ops/flags', body),
  kill: (key: string, body: { killed: boolean; reason: string }) => http.post<FlagView>(`${f(key)}/kill-switch`, body),
  setTarget: (key: string, tenantId: UUID, body: TargetChange) => http.put<unknown>(`${f(key)}/tenants/${tenantId}`, body),
  /** D-dev3-02: drop the operator row of a configured toggle (the configuration applies again). */
  resetToConfig: (key: string, reason: string) => http.delete<FlagView>(f(key), { params: { reason } }),
  removeTarget: (key: string, tenantId: UUID, reason: string) =>
    http.delete<unknown>(`${f(key)}/tenants/${tenantId}`, { params: { reason } }),
};
