import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { integrationApi, type ApiClientRequest, type DeliveryStatus, type WebhookRequest } from './api';

const LONG = 10 * 60_000;

/** Integration data hangs under `['saas', 'integration']`. */
export const integrationKeys = {
  all: ['saas', 'integration'] as const,
  clients: ['saas', 'integration', 'api-clients'] as const,
  scopes: ['saas', 'integration', 'api-scopes'] as const,
  usage: (id: UUID) => ['saas', 'integration', 'api-clients', id, 'usage'] as const,
  legalEntities: ['saas', 'integration', 'legal-entities'] as const,
  webhooks: ['saas', 'integration', 'webhooks'] as const,
  webhookEventTypes: ['saas', 'integration', 'webhook-event-types'] as const,
  deliveries: (f: { subscriptionId?: UUID; status?: DeliveryStatus }) => ['saas', 'integration', 'webhooks', 'deliveries', f] as const,
  delivery: (id: UUID) => ['saas', 'integration', 'webhooks', 'delivery', id] as const,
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

export const useWebhooks = () => useQuery({ queryKey: integrationKeys.webhooks, queryFn: integrationApi.webhooks });
export const useWebhookEventTypes = () =>
  useQuery({ queryKey: integrationKeys.webhookEventTypes, queryFn: integrationApi.webhookEventTypes, staleTime: LONG });
export const useDeliveries = (f: { subscriptionId?: UUID; status?: DeliveryStatus }) =>
  useQuery({ queryKey: integrationKeys.deliveries(f), queryFn: () => integrationApi.deliveries(f) });
export const useDelivery = (id: UUID | null) =>
  useQuery({ queryKey: integrationKeys.delivery(id ?? ''), queryFn: () => integrationApi.delivery(id as UUID), enabled: !!id });

function useWebhookMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: integrationKeys.webhooks }) });
}

export const useCreateWebhook = () => useWebhookMutation((v: WebhookRequest) => integrationApi.createWebhook(v));
export const useUpdateWebhook = () =>
  useWebhookMutation((v: { id: UUID; body: Partial<WebhookRequest> }) => integrationApi.updateWebhook(v.id, v.body));
export const useRotateWebhookSecret = () => useWebhookMutation((id: UUID) => integrationApi.rotateWebhookSecret(id));
export const useDeleteWebhook = () => useWebhookMutation((id: UUID) => integrationApi.deleteWebhook(id));
export const useTestWebhook = () => useWebhookMutation((id: UUID) => integrationApi.testWebhook(id));
export const useReplayDelivery = () => useWebhookMutation((id: UUID) => integrationApi.replay(id));
