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

export const integrationApi = {
  scopes: () => http.get<ApiScope[]>('/saas/api-clients/scopes'),
  clients: () => http.get<ApiClientView[]>('/saas/api-clients'),
  usage: (id: UUID, days = 30) => http.get<ApiUsage[]>(`/saas/api-clients/${id}/usage`, { params: { days } }),
  create: (body: ApiClientRequest) => http.post<Issued>('/saas/api-clients', body),
  update: (id: UUID, body: Omit<ApiClientRequest, 'kind'>) => http.put<ApiClientView>(`/saas/api-clients/${id}`, body),
  rotate: (id: UUID, immediate: boolean) => http.post<Issued>(`/saas/api-clients/${id}/rotate`, { immediate }),
  revoke: (id: UUID, reason: string) => http.post<ApiClientView>(`/saas/api-clients/${id}/revoke`, { reason }),
  legalEntities: () => http.get<LegalEntityRef[]>('/core/legal-entities'),
};
