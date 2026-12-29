import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { flagsApi, type FlagChange, type TargetChange } from './api';

/** Everything of the governance slice hangs under `['platform', 'governance']`. */
export const govKeys = {
  all: ['platform', 'governance'] as const,
  flags: () => ['platform', 'governance', 'flags'] as const,
};

export const useFlags = () => useQuery({ queryKey: govKeys.flags(), queryFn: flagsApi.list });

function useFlagMutation<V>(fn: (v: V) => Promise<unknown>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: govKeys.flags() }) });
}

export const useSaveFlag = () => useFlagMutation((body: FlagChange) => flagsApi.save(body));
export const useKillFlag = () =>
  useFlagMutation((v: { key: string; killed: boolean; reason: string }) => flagsApi.kill(v.key, { killed: v.killed, reason: v.reason }));
export const useSetFlagTarget = () =>
  useFlagMutation((v: { key: string; tenantId: UUID; body: TargetChange }) => flagsApi.setTarget(v.key, v.tenantId, v.body));
export const useRemoveFlagTarget = () =>
  useFlagMutation((v: { key: string; tenantId: UUID; reason: string }) => flagsApi.removeTarget(v.key, v.tenantId, v.reason));
export const useResetFlag = () => useFlagMutation((v: { key: string; reason: string }) => flagsApi.resetToConfig(v.key, v.reason));
