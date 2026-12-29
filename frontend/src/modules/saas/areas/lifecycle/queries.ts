import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { lifecycleApi, type HoldRequest, type SandboxRequest } from './api';

/** Everything of this area hangs under `['saas', 'lifecycle']`. */
export const lifecycleKeys = {
  all: ['saas', 'lifecycle'] as const,
  offboarding: ['saas', 'lifecycle', 'offboarding'] as const,
  holds: (activeOnly: boolean) => ['saas', 'lifecycle', 'holds', activeOnly] as const,
  runs: ['saas', 'lifecycle', 'runs'] as const,
  run: (id: UUID) => ['saas', 'lifecycle', 'runs', id] as const,
  sandboxes: ['saas', 'lifecycle', 'sandboxes'] as const,
};

/** Polls while an export is being built (status REQUESTED / RUNNING). */
export const useOffboarding = () =>
  useQuery({
    queryKey: lifecycleKeys.offboarding,
    queryFn: lifecycleApi.offboarding,
    refetchInterval: (q) => (q.state.data?.exports.some((e) => e.status === 'REQUESTED' || e.status === 'RUNNING') ? 15_000 : false),
  });

export function useRequestExport() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (reason?: string) => lifecycleApi.requestExport(reason),
    onSuccess: () => qc.invalidateQueries({ queryKey: lifecycleKeys.offboarding }),
  });
}

export const useExportLink = () => useMutation({ mutationFn: (id: UUID) => lifecycleApi.exportLink(id) });
export const useExportPassphrase = () => useMutation({ mutationFn: (id: UUID) => lifecycleApi.exportPassphrase(id) });

export const useHolds = (activeOnly: boolean) =>
  useQuery({ queryKey: lifecycleKeys.holds(activeOnly), queryFn: () => lifecycleApi.holds(activeOnly) });

export function usePlaceHold() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: HoldRequest) => lifecycleApi.placeHold(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['saas', 'lifecycle', 'holds'] }),
  });
}

export function useReleaseHold() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, reason }: { id: UUID; reason: string }) => lifecycleApi.releaseHold(id, reason),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['saas', 'lifecycle', 'holds'] }),
  });
}

export const useRetentionRuns = () => useQuery({ queryKey: lifecycleKeys.runs, queryFn: lifecycleApi.retentionRuns });
export const useRetentionRun = (id: UUID | null) =>
  useQuery({ queryKey: lifecycleKeys.run(id ?? ''), queryFn: () => lifecycleApi.retentionRun(id as UUID), enabled: !!id });

export function useStartRetentionRun() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (dryRun: boolean) => lifecycleApi.startRetentionRun(dryRun),
    onSuccess: (v) => {
      qc.setQueryData(lifecycleKeys.run(v.run.id), v);
      return qc.invalidateQueries({ queryKey: lifecycleKeys.runs });
    },
  });
}

/** Polls while a sandbox is being prepared (REQUESTED / PROVISIONING). */
export const useSandboxes = () =>
  useQuery({
    queryKey: lifecycleKeys.sandboxes,
    queryFn: lifecycleApi.sandboxes,
    refetchInterval: (q) => (q.state.data?.some((s) => s.status === 'REQUESTED' || s.status === 'PROVISIONING') ? 15_000 : false),
  });

export function useRequestSandbox() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: SandboxRequest) => lifecycleApi.requestSandbox(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: lifecycleKeys.sandboxes }),
  });
}
