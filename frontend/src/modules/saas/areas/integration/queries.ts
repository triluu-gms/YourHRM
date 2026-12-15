import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { integrationApi, type ApiClientRequest } from './api';

const LONG = 10 * 60_000;

/** Integration data hangs under `['saas', 'integration']`. */
export const integrationKeys = {
  all: ['saas', 'integration'] as const,
  clients: ['saas', 'integration', 'api-clients'] as const,
  scopes: ['saas', 'integration', 'api-scopes'] as const,
  usage: (id: UUID) => ['saas', 'integration', 'api-clients', id, 'usage'] as const,
  legalEntities: ['saas', 'integration', 'legal-entities'] as const,
};

export const useApiClients = () => useQuery({ queryKey: integrationKeys.clients, queryFn: integrationApi.clients });
export const useApiScopes = () => useQuery({ queryKey: integrationKeys.scopes, queryFn: integrationApi.scopes, staleTime: LONG });
export const useApiUsage = (id: UUID | null) =>
  useQuery({ queryKey: integrationKeys.usage(id ?? ''), queryFn: () => integrationApi.usage(id as UUID), enabled: !!id });
export const useLegalEntities = () =>
  useQuery({ queryKey: integrationKeys.legalEntities, queryFn: integrationApi.legalEntities, staleTime: LONG });

function useClientMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: integrationKeys.clients }) });
}

export const useCreateApiClient = () => useClientMutation((v: ApiClientRequest) => integrationApi.create(v));
export const useUpdateApiClient = () =>
  useClientMutation((v: { id: UUID; body: Omit<ApiClientRequest, 'kind'> }) => integrationApi.update(v.id, v.body));
export const useRotateApiClient = () =>
  useClientMutation((v: { id: UUID; immediate: boolean }) => integrationApi.rotate(v.id, v.immediate));
export const useRevokeApiClient = () => useClientMutation((v: { id: UUID; reason: string }) => integrationApi.revoke(v.id, v.reason));
