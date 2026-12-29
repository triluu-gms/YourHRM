import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISOInstant, UUID } from '@/shared/api';
import { platformHttp as http } from '../session';

/** Clusters and tier moves (`PlatformTierMoveController`, BR-SAAS-022, ADR-0036). */

export type ClusterKind = 'POOL' | 'DEDICATED';
export type ClusterStatus = 'ACTIVE' | 'DRAINING' | 'RETIRED';
export type MoveStatus = 'PLANNED' | 'FROZEN' | 'VERIFIED' | 'DONE' | 'ROLLED_BACK' | 'CANCELLED';

/** `TierMoveStore.Cluster`. */
export interface Cluster {
  id: string;
  kind: ClusterKind;
  region: string;
  status: ClusterStatus;
  capacityEmployees?: number | null;
  description?: string | null;
  tenants: number;
  createdAt: ISOInstant;
}

/** `TierMoveService.MoveView`. */
export interface TierMove {
  id: UUID;
  tenantId: UUID;
  rehearsal: boolean;
  fromCluster: string;
  fromTier: string;
  toCluster: string;
  toTier: string;
  status: MoveStatus;
  plannedStart: ISOInstant;
  maxDowntimeMinutes: number;
  reason?: string | null;
  runbookRef?: string | null;
  frozenAt?: ISOInstant | null;
  copyStartedAt?: ISOInstant | null;
  copyFinishedAt?: ISOInstant | null;
  verifiedAt?: ISOInstant | null;
  finishedAt?: ISOInstant | null;
  downtimeMinutes?: number | null;
  withinWindow: boolean;
  sourceCounts?: Record<string, number> | null;
  targetCounts?: Record<string, number> | null;
  identityStep?: string | null;
  outcomeNote?: string | null;
  createdAt: ISOInstant;
}

export interface ClusterRequest {
  id: string;
  kind: ClusterKind;
  capacityEmployees?: number | null;
  description?: string | null;
}

export interface PlanRequest {
  toCluster: string;
  plannedStart: ISOInstant;
  rehearsal: boolean;
  maxDowntimeMinutes?: number | null;
  reason: string;
  runbookRef?: string | null;
}

export interface VerifyRequest {
  copyStartedAt: ISOInstant;
  copyFinishedAt: ISOInstant;
  sourceCounts: Record<string, number>;
  targetCounts: Record<string, number>;
}

const P = '/platform/ops';

export const tierApi = {
  clusters: () => http.get<Cluster[]>(`${P}/clusters`),
  registerCluster: (body: ClusterRequest) => http.post<Cluster>(`${P}/clusters`, body),
  clusterStatus: (id: string, status: ClusterStatus) => http.put<Cluster>(`${P}/clusters/${encodeURIComponent(id)}/status`, { status }),
  moves: (tenantId?: UUID) => http.get<TierMove[]>(`${P}/tier-moves`, { params: { tenantId } }),
  plan: (tenantId: UUID, body: PlanRequest) => http.post<TierMove>(`${P}/tenants/${tenantId}/tier-moves`, body),
  freeze: (id: UUID) => http.post<TierMove>(`${P}/tier-moves/${id}/freeze`),
  verify: (id: UUID, body: VerifyRequest) => http.post<TierMove>(`${P}/tier-moves/${id}/verify`, body),
  switchOver: (id: UUID, identityStep?: string | null) => http.post<TierMove>(`${P}/tier-moves/${id}/switch`, { identityStep }),
  rollBack: (id: UUID, note: string) => http.post<TierMove>(`${P}/tier-moves/${id}/rollback`, { note }),
};

export const tierKeys = {
  all: ['platform', 'tiers'] as const,
  clusters: ['platform', 'tiers', 'clusters'] as const,
  moves: ['platform', 'tiers', 'moves'] as const,
};

export const useClusters = () => useQuery({ queryKey: tierKeys.clusters, queryFn: tierApi.clusters });
export const useTierMoves = () => useQuery({ queryKey: tierKeys.moves, queryFn: () => tierApi.moves() });

/** Every write refreshes clusters (tenant counts) and moves. */
export function useTierMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: tierKeys.all }) });
}

/** "table,count" lines or a JSON object (the output of `saas.tenant_row_counts`) as counts per table. */
export function parseCounts(text: string): Record<string, number> | null {
  const s = text.trim();
  if (!s) return null;
  if (s.startsWith('{')) {
    try {
      const o = JSON.parse(s) as Record<string, unknown>;
      const out: Record<string, number> = {};
      for (const [k, v] of Object.entries(o)) {
        const n = Number(v);
        if (!Number.isFinite(n)) return null;
        out[k] = n;
      }
      return out;
    } catch {
      return null;
    }
  }
  const out: Record<string, number> = {};
  for (const line of s.split(/\r?\n/)) {
    if (!line.trim()) continue;
    const [table, count] = line.split(/[,;\t|]/).map((x) => x.trim());
    const n = Number(count);
    if (!table || !Number.isFinite(n)) return null;
    out[table] = n;
  }
  return out;
}
