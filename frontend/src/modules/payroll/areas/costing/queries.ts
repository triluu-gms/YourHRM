import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { costingApi } from './api';

/** Everything of this area hangs under `['pay', 'costing']`. */
export const costingKeys = {
  all: ['pay', 'costing'] as const,
  rules: ['pay', 'costing', 'rules'] as const,
  hours: (m: ISODate) => ['pay', 'costing', 'hours', m] as const,
  allocation: (runId: UUID) => ['pay', 'costing', 'allocation', runId] as const,
  template: ['pay', 'costing', 'template'] as const,
  applications: ['pay', 'costing', 'applications'] as const,
  fx: ['pay', 'costing', 'fx'] as const,
  netScope: ['pay', 'costing', 'net-scope'] as const,
};

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: costingKeys.all }) });
}

export const useAllocRules = () => useQuery({ queryKey: costingKeys.rules, queryFn: costingApi.rules });
export const useProjectHours = (m: ISODate) => useQuery({ queryKey: costingKeys.hours(m), queryFn: () => costingApi.hours(m) });
export const useRunAllocation = (runId: UUID | undefined) =>
  useQuery({ queryKey: costingKeys.allocation(runId ?? ''), queryFn: () => costingApi.allocation(runId as UUID), enabled: !!runId });
export const useCreateAllocRule = () => useInvalidating(costingApi.createRule);
export const useDeleteAllocRule = () => useInvalidating((a: { id: UUID; version: number }) => costingApi.deleteRule(a.id, a.version));
export const useSaveHours = () => useInvalidating((a: { month: ISODate; rows: Parameters<typeof costingApi.saveHours>[1] }) => costingApi.saveHours(a.month, a.rows));
export const useDeleteHours = () => useInvalidating(costingApi.deleteHours);
export const useAllocate = () => useInvalidating(costingApi.allocate);

export const useStarterTemplate = () => useQuery({ queryKey: costingKeys.template, queryFn: costingApi.template, staleTime: 5 * 60_000 });
export const useTemplateApplications = () => useQuery({ queryKey: costingKeys.applications, queryFn: costingApi.applications });
export const useApplyTemplate = () => useInvalidating(costingApi.applyTemplate);

export const useFxPolicies = () => useQuery({ queryKey: costingKeys.fx, queryFn: costingApi.fxPolicies });
export const useCreateFxPolicy = () => useInvalidating(costingApi.createFxPolicy);
export const useDeleteFxPolicy = () => useInvalidating((a: { id: UUID; version: number }) => costingApi.deleteFxPolicy(a.id, a.version));

export const useNetScopeRules = () => useQuery({ queryKey: costingKeys.netScope, queryFn: costingApi.netScopeRules });
export const useCreateNetScopeRule = () => useInvalidating(costingApi.createNetScopeRule);
export const useDeleteNetScopeRule = () => useInvalidating((a: { id: UUID; version: number }) => costingApi.deleteNetScopeRule(a.id, a.version));

export const useEstimate = () => useMutation({ mutationFn: costingApi.estimate });
