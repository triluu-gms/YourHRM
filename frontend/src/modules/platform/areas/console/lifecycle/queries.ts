import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { lifecycleApi, type OperatorHoldRequest } from './api';

/** Everything of the lifecycle console hangs under `['platform', 'lifecycle']`. */
export const lifecycleKeys = {
  all: ['platform', 'lifecycle'] as const,
  tenant: (id: UUID) => ['platform', 'lifecycle', 'tenant', id] as const,
  exports: (id: UUID) => ['platform', 'lifecycle', 'tenant', id, 'exports'] as const,
  holds: (id: UUID) => ['platform', 'lifecycle', 'tenant', id, 'holds'] as const,
  footprint: (id: UUID) => ['platform', 'lifecycle', 'tenant', id, 'footprint'] as const,
  runs: (id: UUID) => ['platform', 'lifecycle', 'tenant', id, 'runs'] as const,
  allExports: (status?: string) => ['platform', 'lifecycle', 'exports', status ?? ''] as const,
  allRuns: ['platform', 'lifecycle', 'runs'] as const,
  sandboxes: ['platform', 'lifecycle', 'sandboxes'] as const,
  coverage: ['platform', 'lifecycle', 'export-coverage'] as const,
};

export const useTenantExports = (id: UUID) => useQuery({ queryKey: lifecycleKeys.exports(id), queryFn: () => lifecycleApi.exports(id) });
export const useTenantHolds = (id: UUID) => useQuery({ queryKey: lifecycleKeys.holds(id), queryFn: () => lifecycleApi.holds(id) });
export const useFootprint = (id: UUID, enabled: boolean) =>
  useQuery({ queryKey: lifecycleKeys.footprint(id), queryFn: () => lifecycleApi.footprint(id), enabled });
export const usePurgeRuns = (id: UUID, enabled: boolean) =>
  useQuery({ queryKey: lifecycleKeys.runs(id), queryFn: () => lifecycleApi.runs(id), enabled });
export const useAllExports = (status?: string) =>
  useQuery({ queryKey: lifecycleKeys.allExports(status), queryFn: () => lifecycleApi.allExports(status) });
export const useExportCoverage = () => useQuery({ queryKey: lifecycleKeys.coverage, queryFn: lifecycleApi.exportCoverage });
export const useAllPurgeRuns = () => useQuery({ queryKey: lifecycleKeys.allRuns, queryFn: lifecycleApi.allRuns });

/** Every write of a tenant refreshes all of that tenant's lifecycle data and the global lists. */
function useTenantMutation<V, R>(id: UUID, fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => Promise.all([qc.invalidateQueries({ queryKey: lifecycleKeys.tenant(id) }), qc.invalidateQueries({ queryKey: lifecycleKeys.allRuns })]),
  });
}

export const useOperatorRequestExport = (id: UUID) => useTenantMutation(id, (reason: string) => lifecycleApi.requestExport(id, reason));
export const useOperatorLink = (id: UUID) =>
  useMutation({ mutationFn: ({ exportId, reason }: { exportId: UUID; reason: string }) => lifecycleApi.link(id, exportId, reason) });
export const useOperatorPassphrase = (id: UUID) =>
  useMutation({ mutationFn: ({ exportId, reason }: { exportId: UUID; reason: string }) => lifecycleApi.passphrase(id, exportId, reason) });
export const useSetRetention = (id: UUID) => useTenantMutation(id, (days: number | null) => lifecycleApi.setRetention(id, days));
export const useOperatorPlaceHold = (id: UUID) => useTenantMutation(id, (body: OperatorHoldRequest) => lifecycleApi.placeHold(id, body));
export const useOperatorReleaseHold = (id: UUID) =>
  useTenantMutation(id, ({ holdId, reason }: { holdId: UUID; reason: string }) => lifecycleApi.releaseHold(id, holdId, reason));
export const usePlanPurge = (id: UUID) => useTenantMutation(id, (reason: string) => lifecycleApi.plan(id, reason));
export const useApprovePurge = (id: UUID) => useTenantMutation(id, ({ runId, ticket }: { runId: UUID; ticket: string }) => lifecycleApi.approve(id, runId, ticket));
export const useCancelPurge = (id: UUID) =>
  useTenantMutation(id, ({ runId, reason }: { runId: UUID; reason: string }) => lifecycleApi.cancel(id, runId, reason));

export function useRunLifecycleJobs() {
  const qc = useQueryClient();
  return useMutation({ mutationFn: lifecycleApi.runJobs, onSuccess: () => qc.invalidateQueries({ queryKey: lifecycleKeys.all }) });
}

export const useAllSandboxes = () => useQuery({ queryKey: lifecycleKeys.sandboxes, queryFn: lifecycleApi.sandboxes });

export function useEndSandbox() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ tenantId, id, reason }: { tenantId: UUID; id: UUID; reason: string }) => lifecycleApi.endSandbox(tenantId, id, reason),
    onSuccess: () => qc.invalidateQueries({ queryKey: lifecycleKeys.all }),
  });
}
