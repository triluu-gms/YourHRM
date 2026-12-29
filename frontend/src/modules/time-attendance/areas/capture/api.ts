import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Online time capture (backend `web.capture`, Dev2 ta-p2: BR-ATT-021/023/024/026): device connectors, check-in zones,
 * ESS web check-in and the review of held check-ins. Types mirror `ConnectorService`, `GeofenceService`,
 * `CheckInService` 1:1. GPS / IP / selfie are never part of these views; only the audited `sensitive` read has them.
 */

export const CONNECTOR_TYPES = ['FILE_IMPORT', 'AGENT_PUSH', 'AGENT_PULL', 'DIRECT_PUSH'] as const;
export const ADAPTERS = ['ZKTECO_ADMS', 'HIKVISION_ISAPI', 'GENERIC_JSON', 'FAKE'] as const;

/** `CaptureStore.ConnectorState`. */
export interface ConnectorState {
  deviceId: UUID;
  clockOffsetSec?: number | null;
  clockCheckedAt?: ISOInstant | null;
  clockDriftAlertedAt?: ISOInstant | null;
  lastHeartbeatAt?: ISOInstant | null;
  lastBatchAt?: ISOInstant | null;
  agentVersion?: string | null;
  bufferedCount?: number | null;
  oldestBufferedAt?: ISOInstant | null;
}

/** `CaptureStore.BatchReceipt`. */
export interface BatchReceipt {
  id: UUID;
  deviceId?: UUID | null;
  batchKey: string;
  source: string;
  receivedAt: ISOInstant;
  itemCount: number;
  insertedCount: number;
  duplicateCount: number;
  mergedCount: number;
  quarantinedCount: number;
  rejectedCount: number;
  clockOffsetSec?: number | null;
}

/** `ConnectorService.ConnectorView`. */
export interface ConnectorView {
  deviceId: UUID;
  code: string;
  terminalCode: string;
  legalEntityId?: UUID | null;
  locationId?: UUID | null;
  timeZone?: string | null;
  connectorType: string;
  adapterCode?: string | null;
  applyClockCorrection: boolean;
  status: string;
  version: number;
  state?: ConnectorState | null;
  clockDrifted: boolean;
  recentBatches: BatchReceipt[];
}

export interface ConnectorRequest {
  version: number;
  connectorType: string;
  adapterCode?: string | null;
  applyClockCorrection?: boolean;
}

export interface Wifi {
  id?: UUID | null;
  ssid?: string | null;
  bssid?: string | null;
}

/** `CaptureStore.GeofenceRow`. */
export interface GeofenceView {
  id: UUID;
  code: string;
  name: string;
  legalEntityId: UUID;
  locationId?: UUID | null;
  latitude?: number | null;
  longitude?: number | null;
  radiusM?: number | null;
  status: string;
  version: number;
  wifi: Wifi[];
}

export interface GeofenceRequest {
  version?: number;
  code: string;
  name: string;
  legalEntityId: UUID;
  locationId?: UUID | null;
  latitude?: number | null;
  longitude?: number | null;
  radiusM?: number | null;
  status?: string;
  wifi: Wifi[];
}

/** `CheckInService.CheckInView` (no coordinates, IP or photo). */
export interface CheckInView {
  id: UUID;
  employmentId: UUID;
  channel: 'MOBILE' | 'WEB';
  capturedAt: ISOInstant;
  clientCapturedAt?: ISOInstant | null;
  legalEntityId?: UUID | null;
  locationId?: UUID | null;
  direction: string;
  outcome: 'ACCEPTED' | 'REVIEW' | 'REJECTED';
  reasons: string[];
  geofenceId?: UUID | null;
  distanceM?: number | null;
  accuracyM?: number | null;
  wifiMatched?: boolean | null;
  ipAllowed?: boolean | null;
  mockLocation: boolean;
  integrityFlags: string[];
  hasSelfie: boolean;
  reviewStatus?: 'PENDING' | 'APPROVED' | 'REJECTED' | null;
  reviewedAt?: ISOInstant | null;
  reviewNote?: string | null;
  sensitivePurged: boolean;
}

/** `CheckInService.CheckInOptions`. */
export interface CheckInOptions {
  employmentId: UUID;
  mobileEnabled: boolean;
  webEnabled: boolean;
  webAllowed: boolean;
  zoneMode: string;
  selfieRequired: boolean;
  livenessRequired: boolean;
  locationConsent: boolean;
  selfieConsent: boolean;
  today: CheckInView[];
}

/** `CheckInService.CheckInResult`. */
export interface CheckInResult {
  captureId: UUID;
  replay: boolean;
  channel: string;
  outcome: 'ACCEPTED' | 'REVIEW' | 'REJECTED';
  reasons: string[];
  direction: string;
  punchAt?: ISOInstant | null;
  workDate?: ISODate | null;
  locationKept: boolean;
  selfieKept: boolean;
}

/** `CheckInService.SensitiveView` (audited read). */
export interface SensitiveView {
  captureId: UUID;
  latitude?: number | null;
  longitude?: number | null;
  accuracyM?: number | null;
  ip?: string | null;
  purged: boolean;
}

export interface CheckInQuery {
  from: ISODate;
  to: ISODate;
  reviewStatus?: string;
  outcome?: string;
  limit?: number;
  offset?: number;
}

const BASE = '/attendance';

export const connectorsApi = {
  list: () => http.get<ConnectorView[]>(`${BASE}/connectors`),
  configure: (deviceId: UUID, body: ConnectorRequest) => http.put<ConnectorView>(`${BASE}/devices/${deviceId}/connector`, body),
};

export const geofencesApi = {
  list: (legalEntityId?: UUID) => http.get<GeofenceView[]>(`${BASE}/geofences`, { params: { legalEntityId } }),
  create: (body: GeofenceRequest) => http.post<GeofenceView>(`${BASE}/geofences`, body),
  update: (id: UUID, body: GeofenceRequest) => http.put<GeofenceView>(`${BASE}/geofences/${id}`, body),
};

export const checkInApi = {
  options: () => http.get<CheckInOptions>(`${BASE}/me/check-in`),
  /** ESS web check-in; `clientRef` makes a retry idempotent. */
  web: (clientRef: string, direction: 'IN' | 'OUT') =>
    http.post<CheckInResult>(`${BASE}/me/check-ins/web`, { clientRef, direction }),
  list: (q: CheckInQuery) => http.get<CheckInView[]>(`${BASE}/check-ins`, { params: { ...q } }),
  decide: (id: UUID, approve: boolean, note?: string) =>
    http.post<CheckInView>(`${BASE}/check-ins/${id}/decision`, { approve, note: note || undefined }),
  sensitive: (id: UUID) => http.get<SensitiveView>(`${BASE}/check-ins/${id}/sensitive`),
};
