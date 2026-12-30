import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  integrationApi,
  type ApiClientRequest,
  type ChannelChange,
  type ConnectionRequest,
  type DeliveryStatus,
  type MessageStatus,
  type MessagingChannel,
  type OptOut,
  type WebhookRequest,
} from './api';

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
  connectors: ['saas', 'integration', 'connectors'] as const,
  connections: ['saas', 'integration', 'connections'] as const,
  runs: (connectionId?: UUID) => ['saas', 'integration', 'connections', 'runs', connectionId ?? null] as const,
  messagingProviders: ['saas', 'integration', 'messaging-providers'] as const,
  messagingChannels: ['saas', 'integration', 'messaging', 'channels'] as const,
  messages: (f: { channel?: MessagingChannel; status?: MessageStatus }) => ['saas', 'integration', 'messaging', 'messages', f] as const,
  myOptOuts: ['saas', 'integration', 'messaging-me', 'opt-outs'] as const,
  myDevices: ['saas', 'integration', 'messaging-me', 'devices'] as const,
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

export const useConnectors = () => useQuery({ queryKey: integrationKeys.connectors, queryFn: integrationApi.connectors, staleTime: LONG });
export const useConnections = () => useQuery({ queryKey: integrationKeys.connections, queryFn: integrationApi.connections });
export const useRuns = (connectionId?: UUID) =>
  useQuery({
    queryKey: integrationKeys.runs(connectionId),
    queryFn: () => integrationApi.runs(connectionId),
    // runs are executed by the integration worker: follow the queued ones until they end
    refetchInterval: (q) => (q.state.data?.some((r) => r.status === 'RUNNING') ? 3000 : false),
  });

function useHubMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: integrationKeys.connections }) });
}

export const useCreateConnection = () => useHubMutation((v: ConnectionRequest) => integrationApi.createConnection(v));
export const useUpdateConnection = () =>
  useHubMutation((v: { id: UUID; body: ConnectionRequest }) => integrationApi.updateConnection(v.id, v.body));
export const useSetCredentials = () =>
  useHubMutation((v: { id: UUID; values: Record<string, string> }) => integrationApi.setCredentials(v.id, v.values));
export const useAssessTransfer = () =>
  useHubMutation((v: { id: UUID; reference: string }) => integrationApi.assessTransfer(v.id, v.reference));
export const useDeleteConnection = () => useHubMutation((id: UUID) => integrationApi.deleteConnection(id));
export const useTestConnection = () => useHubMutation((id: UUID) => integrationApi.testConnection(id));
export const useRunConnection = () =>
  useHubMutation((v: { id: UUID; operation: string; input: Record<string, unknown> }) => integrationApi.runConnection(v.id, v.operation, v.input));
export const useRetryRun = () => useHubMutation((id: UUID) => integrationApi.retryRun(id));

export const useMessagingProviders = () =>
  useQuery({ queryKey: integrationKeys.messagingProviders, queryFn: integrationApi.messagingProviders, staleTime: LONG });
export const useMessagingChannels = () => useQuery({ queryKey: integrationKeys.messagingChannels, queryFn: integrationApi.messagingChannels });
export const useMessages = (f: { channel?: MessagingChannel; status?: MessageStatus }) =>
  useQuery({ queryKey: integrationKeys.messages(f), queryFn: () => integrationApi.messages(f) });

function useMessagingMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: ['saas', 'integration', 'messaging'] }) });
}

export const useUpdateChannel = () =>
  useMessagingMutation((v: { channel: MessagingChannel; body: ChannelChange }) => integrationApi.updateChannel(v.channel, v.body));
export const useSetChannelCredentials = () =>
  useMessagingMutation((v: { channel: MessagingChannel; values: Record<string, string> }) =>
    integrationApi.setChannelCredentials(v.channel, v.values),
  );

export const useMyOptOuts = () => useQuery({ queryKey: integrationKeys.myOptOuts, queryFn: integrationApi.myOptOuts });
export const useMyDevices = () => useQuery({ queryKey: integrationKeys.myDevices, queryFn: integrationApi.myDevices });
function useMeMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => qc.invalidateQueries({ queryKey: ['saas', 'integration', 'messaging-me'] }) });
}
export const useSaveMyOptOuts = () => useMeMutation((v: OptOut[]) => integrationApi.saveMyOptOuts(v));
export const useRemoveDevice = () => useMeMutation((id: UUID) => integrationApi.removeDevice(id));
