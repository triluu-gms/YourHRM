import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/*
 * Integration slice (Phase 2, dev4): API clients (BR-SAAS-056), webhooks (058), the integration hub (068) and the
 * messaging channels (066). Types restate the records of `ApiClientController` / `ApiClientService`.
 */

export const API_CLIENT_KINDS = ['API_KEY', 'OAUTH_CLIENT'] as const;
export type ApiClientKind = (typeof API_CLIENT_KINDS)[number];

/** `ApiScopes.Scope`. */
export interface ApiScope {
  code: string;
  labelVi: string;
  labelEn: string;
}

/** `ApiClientStore.Client` (never the secret: only its last 4 characters). */
export interface ApiClient {
  tenantId: UUID;
  id: UUID;
  name: string;
  description?: string | null;
  kind: ApiClientKind;
  clientId: string;
  /** Null when the secret is held in Keycloak (D-dev4-01). */
  secretLast4?: string | null;
  credentialProvider?: 'LOCAL' | 'KEYCLOAK';
  scopes: string[];
  legalEntityIds: UUID[];
  rateLimitPerMinute?: number | null;
  dailyQuota?: number | null;
  status: 'ACTIVE' | 'REVOKED';
  expiresAt?: ISOInstant | null;
  previousValidUntil?: ISOInstant | null;
  rotatedAt?: ISOInstant | null;
  revokedAt?: ISOInstant | null;
  revokeReason?: string | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
}

/** `ApiClientService.ClientView`. */
export interface ApiClientView {
  client: ApiClient;
  expired: boolean;
  requestsToday: number;
  requests30d: number;
  errors30d: number;
  throttled30d: number;
  lastUsedAt?: ISOInstant | null;
}

/** `ApiClientService.Issued`: the secret (and the full API key) is shown once. */
export interface Issued {
  client: ApiClientView;
  clientId: string;
  secret: string;
  apiKey?: string | null;
}

/** `ApiClientStore.Usage`. */
export interface ApiUsage {
  apiClientId: UUID;
  date: ISODate;
  requests: number;
  errors: number;
  throttled: number;
  lastUsedAt?: ISOInstant | null;
}

export interface ApiClientRequest {
  name: string;
  description?: string | null;
  kind?: ApiClientKind;
  scopes: string[];
  legalEntityIds?: UUID[];
  rateLimitPerMinute?: number | null;
  dailyQuota?: number | null;
  expiresAt?: ISOInstant | null;
}

/** Core's `/core/legal-entities` lookup. */
export interface LegalEntityRef {
  id: UUID;
  code: string;
  current?: { legalNameVi?: string | null; legalNameEn?: string | null; shortName?: string | null } | null;
}

// ------------------------------------------------------------------------------------------------ webhooks (BR-SAAS-058)

/** `WebhookEvents.EventType`. */
export interface WebhookEventType {
  code: string;
  labelVi: string;
  labelEn: string;
  readScope?: string | null;
}

export type WebhookStatus = 'ACTIVE' | 'PAUSED';

/** `WebhookStore.Subscription` (never the secret: only its last 4 characters). */
export interface WebhookSubscription {
  tenantId: UUID;
  id: UUID;
  name: string;
  url: string;
  eventTypes: string[];
  legalEntityIds: UUID[];
  secretLast4: string;
  status: WebhookStatus;
  apiClientId?: UUID | null;
  createdAt: ISOInstant;
  updatedAt: ISOInstant;
}

export const DELIVERY_STATUSES = ['PENDING', 'SUCCEEDED', 'DEAD', 'CANCELLED'] as const;
export type DeliveryStatus = (typeof DELIVERY_STATUSES)[number];

/** `WebhookStore.Delivery`. */
export interface WebhookDelivery {
  id: UUID;
  subscriptionId: UUID;
  eventId: UUID;
  eventType: string;
  sourceEventType?: string | null;
  payload: string;
  status: DeliveryStatus;
  attempts: number;
  replays: number;
  nextAttemptAt?: ISOInstant | null;
  lastAttemptAt?: ISOInstant | null;
  lastHttpStatus?: number | null;
  lastError?: string | null;
  deliveredAt?: ISOInstant | null;
  createdAt: ISOInstant;
}

export interface WebhookAttempt {
  attemptNo: number;
  attemptedAt: ISOInstant;
  httpStatus?: number | null;
  durationMs?: number | null;
  error?: string | null;
}

export interface WebhookRequest {
  name: string;
  url: string;
  eventTypes: string[];
  legalEntityIds?: UUID[];
  status?: WebhookStatus;
}

export interface WebhookIssued {
  subscription: WebhookSubscription;
  secret: string;
}

// ------------------------------------------------------------------------------------------------ hub (BR-SAAS-068)

export interface ConnectorField {
  name: string;
  labelVi: string;
  labelEn: string;
  required: boolean;
}

/** `IntegrationConnector.Descriptor`. */
export interface Connector {
  code: string;
  category: string;
  nameVi: string;
  nameEn: string;
  vendor: string;
  stub: boolean;
  configFields: ConnectorField[];
  credentialFields: ConnectorField[];
  operations: string[];
  /** D-dev4-15: OUTSIDE_VN connections wait for the cross-border transfer assessment. */
  dataResidency: 'VN' | 'OUTSIDE_VN';
  egressHosts: string[];
}

/** `IntegrationHubService.ConnectionView`: never a credential value. */
export interface ConnectionView {
  id: UUID;
  connectorCode: string;
  connectorName: string;
  stub: boolean;
  name: string;
  legalEntityId?: UUID | null;
  config: Record<string, unknown>;
  credentialFields: string[];
  credentialsSetAt?: ISOInstant | null;
  credentialsComplete: boolean;
  status: 'ACTIVE' | 'DISABLED';
  alertOnFailure: boolean;
  lastRunAt?: ISOInstant | null;
  lastRunStatus?: 'SUCCEEDED' | 'FAILED' | null;
  createdAt: ISOInstant;
  dataResidency?: 'VN' | 'OUTSIDE_VN' | null;
  /** True while a connector hosted abroad has no recorded transfer assessment: it can be neither enabled nor run. */
  transferAssessmentRequired?: boolean;
  transferAssessedAt?: ISOInstant | null;
  transferAssessmentRef?: string | null;
}

/** `IntegrationHubService.RunView` (request / response masked by the hub). */
export interface RunView {
  id: UUID;
  connectionId: UUID;
  operation: string;
  status: 'RUNNING' | 'SUCCEEDED' | 'FAILED';
  attempt: number;
  retryOf?: UUID | null;
  trigger: string;
  request: Record<string, unknown>;
  response: Record<string, unknown>;
  externalRef?: string | null;
  error?: string | null;
  startedAt: ISOInstant;
  finishedAt?: ISOInstant | null;
  retried: boolean;
}

export interface ConnectionRequest {
  connectorCode?: string;
  name?: string;
  legalEntityId?: UUID | null;
  config?: Record<string, unknown>;
  status?: 'ACTIVE' | 'DISABLED';
  alertOnFailure?: boolean;
}

// ------------------------------------------------------------------------------------------------ messaging (BR-SAAS-066)

export const MESSAGING_CHANNELS = ['SMS', 'ZALO_ZNS', 'PUSH'] as const;
export type MessagingChannel = (typeof MESSAGING_CHANNELS)[number];

/** `MessagingProvider.Descriptor`. */
export interface MessagingProvider {
  code: string;
  channel: MessagingChannel;
  nameVi: string;
  nameEn: string;
  simulated: boolean;
  dataResidency: 'VN' | 'OUTSIDE_VN';
  credentialFields: ConnectorField[];
}

/** `MessagingService.ChannelView`: never a credential value. */
export interface ChannelView {
  channel: MessagingChannel;
  providerCode: string;
  enabled: boolean;
  senderName?: string | null;
  senderRegistered: boolean;
  credentialFields: string[];
  credentialsComplete: boolean;
  eventCodes: string[];
  windowStart: string;
  windowEnd: string;
  updatedAt?: ISOInstant | null;
}

export interface ChannelChange {
  providerCode?: string;
  enabled?: boolean;
  senderName?: string | null;
  senderRegistered?: boolean;
  eventCodes?: string[];
  windowStart?: string;
  windowEnd?: string;
}

export type MessageStatus = 'QUEUED' | 'SENT' | 'DELIVERED' | 'FAILED' | 'SUPPRESSED';

/** `MessagingService.MessageView` (destination masked). */
export interface MessageView {
  id: UUID;
  channel: MessagingChannel;
  purpose: 'NOTIFICATION' | 'OTP' | 'TRANSACTIONAL';
  eventCode?: string | null;
  category?: string | null;
  recipientMasked?: string | null;
  status: MessageStatus;
  suppressedReason?: string | null;
  providerCode?: string | null;
  attempts: number;
  lastError?: string | null;
  notBefore?: ISOInstant | null;
  createdAt: ISOInstant;
  sentAt?: ISOInstant | null;
}

export interface OptOut {
  channel: MessagingChannel;
  category: string;
}

export interface PushDevice {
  id: UUID;
  platform: 'ANDROID' | 'IOS' | 'WEB';
  createdAt: ISOInstant;
  lastSeenAt: ISOInstant;
}

export const integrationApi = {
  scopes: () => http.get<ApiScope[]>('/saas/api-clients/scopes'),
  clients: () => http.get<ApiClientView[]>('/saas/api-clients'),
  usage: (id: UUID, days = 30) => http.get<ApiUsage[]>(`/saas/api-clients/${id}/usage`, { params: { days } }),
  create: (body: ApiClientRequest) => http.post<Issued>('/saas/api-clients', body),
  update: (id: UUID, body: Omit<ApiClientRequest, 'kind'>) => http.put<ApiClientView>(`/saas/api-clients/${id}`, body),
  rotate: (id: UUID, immediate: boolean) => http.post<Issued>(`/saas/api-clients/${id}/rotate`, { immediate }),
  revoke: (id: UUID, reason: string) => http.post<ApiClientView>(`/saas/api-clients/${id}/revoke`, { reason }),
  legalEntities: () => http.get<LegalEntityRef[]>('/core/legal-entities'),

  webhookEventTypes: () => http.get<WebhookEventType[]>('/saas/webhooks/event-types'),
  webhooks: () => http.get<WebhookSubscription[]>('/saas/webhooks'),
  createWebhook: (body: WebhookRequest) => http.post<WebhookIssued>('/saas/webhooks', body),
  updateWebhook: (id: UUID, body: Partial<WebhookRequest>) => http.put<WebhookSubscription>(`/saas/webhooks/${id}`, body),
  rotateWebhookSecret: (id: UUID) => http.post<WebhookIssued>(`/saas/webhooks/${id}/rotate-secret`),
  deleteWebhook: (id: UUID) => http.delete<void>(`/saas/webhooks/${id}`),
  testWebhook: (id: UUID) => http.post<WebhookDelivery>(`/saas/webhooks/${id}/test`),
  deliveries: (f: { subscriptionId?: UUID; status?: DeliveryStatus }) =>
    http.get<WebhookDelivery[]>('/saas/webhooks/deliveries', { params: { ...f, limit: 200 } }),
  delivery: (id: UUID) => http.get<{ delivery: WebhookDelivery; attempts: WebhookAttempt[] }>(`/saas/webhooks/deliveries/${id}`),
  replay: (id: UUID) => http.post<WebhookDelivery>(`/saas/webhooks/deliveries/${id}/replay`),

  connectors: () => http.get<Connector[]>('/saas/integrations/connectors'),
  connections: () => http.get<ConnectionView[]>('/saas/integrations/connections'),
  createConnection: (body: ConnectionRequest) => http.post<ConnectionView>('/saas/integrations/connections', body),
  updateConnection: (id: UUID, body: ConnectionRequest) => http.put<ConnectionView>(`/saas/integrations/connections/${id}`, body),
  setCredentials: (id: UUID, values: Record<string, string>) =>
    http.put<ConnectionView>(`/saas/integrations/connections/${id}/credentials`, values),
  deleteConnection: (id: UUID) => http.delete<void>(`/saas/integrations/connections/${id}`),
  assessTransfer: (id: UUID, reference: string) =>
    http.put<ConnectionView>(`/saas/integrations/connections/${id}/transfer-assessment`, { reference }),
  /** Test / run / retry answer the queued (RUNNING) run; the integration worker executes it. */
  testConnection: (id: UUID) => http.post<RunView>(`/saas/integrations/connections/${id}/test`),
  runConnection: (id: UUID, operation: string, input: Record<string, unknown>) =>
    http.post<RunView>(`/saas/integrations/connections/${id}/runs`, { operation, input }),
  runs: (connectionId?: UUID) => http.get<RunView[]>('/saas/integrations/runs', { params: { connectionId, limit: 200 } }),
  retryRun: (id: UUID) => http.post<RunView>(`/saas/integrations/runs/${id}/retry`, { input: {} }),
  run: (id: UUID) => http.get<RunView>(`/saas/integrations/runs/${id}`),

  messagingProviders: () => http.get<MessagingProvider[]>('/saas/messaging/providers'),
  messagingChannels: () => http.get<ChannelView[]>('/saas/messaging/channels'),
  updateChannel: (channel: MessagingChannel, body: ChannelChange) => http.put<ChannelView>(`/saas/messaging/channels/${channel}`, body),
  setChannelCredentials: (channel: MessagingChannel, values: Record<string, string>) =>
    http.put<ChannelView>(`/saas/messaging/channels/${channel}/credentials`, values),
  messages: (f: { channel?: MessagingChannel; status?: MessageStatus }) =>
    http.get<MessageView[]>('/saas/messaging/messages', { params: { ...f, limit: 200 } }),
  myOptOuts: () => http.get<OptOut[]>('/saas/messaging/me/opt-outs'),
  saveMyOptOuts: (optOuts: OptOut[]) => http.put<OptOut[]>('/saas/messaging/me/opt-outs', optOuts),
  myDevices: () => http.get<PushDevice[]>('/saas/messaging/me/push-devices'),
  removeDevice: (id: UUID) => http.delete<void>(`/saas/messaging/me/push-devices/${id}`),
};
