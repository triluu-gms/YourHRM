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
  secretLast4: string;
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
};
