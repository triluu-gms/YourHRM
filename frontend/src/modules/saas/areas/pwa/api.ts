import { http, type ISOInstant, type UUID } from '@/shared/api';

/** `MessagingController.WebPushConfig`: the public VAPID key (null = Web Push off) and the tenant's PUSH switch. */
export interface WebPushConfig {
  enabled: boolean;
  publicKey?: string | null;
  channelEnabled: boolean;
}

/** `MessagingService.DeviceView`. */
export interface RegisteredDevice {
  id: UUID;
  platform: string;
  createdAt: ISOInstant;
  lastSeenAt?: ISOInstant | null;
}

export const pwaApi = {
  webPush: () => http.get<WebPushConfig>('/saas/messaging/me/web-push'),
  /** The browser subscription (JSON) is the WEB device token; stored encrypted, never returned. */
  registerWebDevice: (subscription: string) =>
    http.post<RegisteredDevice>('/saas/messaging/me/push-devices', { platform: 'WEB', token: subscription }),
  removeDevice: (id: UUID) => http.delete<void>(`/saas/messaging/me/push-devices/${id}`),
};
