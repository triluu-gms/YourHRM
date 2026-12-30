/**
 * Web Push of the PWA (SAAS-P2C-12): the browser subscribes with the server's public VAPID key and the subscription
 * (endpoint + keys, JSON) is registered as a WEB push device through SaaS's push channel
 * (`/saas/messaging/me/push-devices`); the server encrypts it at rest and sends a generic text only. iOS allows it only
 * once the app is on the home screen (16.4+).
 */
export function webPushSupported(): boolean {
  return (
    typeof window !== 'undefined' &&
    typeof navigator !== 'undefined' &&
    'serviceWorker' in navigator &&
    'PushManager' in window &&
    'Notification' in window
  );
}

/** base64url (VAPID public key) → bytes for `applicationServerKey`. */
export function base64UrlToBytes(value: string): Uint8Array<ArrayBuffer> {
  const pad = '='.repeat((4 - (value.length % 4)) % 4);
  const b64 = (value + pad).replace(/-/g, '+').replace(/_/g, '/');
  const bin = atob(b64);
  const out = new Uint8Array(new ArrayBuffer(bin.length));
  for (let i = 0; i < bin.length; i++) out[i] = bin.charCodeAt(i);
  return out;
}

async function registration(): Promise<ServiceWorkerRegistration | null> {
  if (!webPushSupported()) return null;
  const existing = await navigator.serviceWorker.getRegistration('/');
  return existing ?? null;
}

/** The current browser subscription, if any. */
export async function currentSubscription(): Promise<PushSubscription | null> {
  const reg = await registration();
  return reg ? reg.pushManager.getSubscription() : null;
}

export type SubscribeResult = { ok: true; subscription: string } | { ok: false; reason: 'unsupported' | 'no-worker' | 'denied' };

/** Asks for the notification permission and subscribes; returns the subscription JSON to register on the server. */
export async function subscribeWebPush(publicKey: string): Promise<SubscribeResult> {
  if (!webPushSupported()) return { ok: false, reason: 'unsupported' };
  const reg = await registration();
  if (!reg) return { ok: false, reason: 'no-worker' };
  const permission = await Notification.requestPermission();
  if (permission !== 'granted') return { ok: false, reason: 'denied' };
  const sub =
    (await reg.pushManager.getSubscription()) ??
    (await reg.pushManager.subscribe({ userVisibleOnly: true, applicationServerKey: base64UrlToBytes(publicKey) }));
  return { ok: true, subscription: JSON.stringify(sub.toJSON()) };
}

/** Removes the browser subscription (the server device is removed by the caller). */
export async function unsubscribeWebPush(): Promise<void> {
  const sub = await currentSubscription();
  if (sub) await sub.unsubscribe();
}

/** The server id of this browser's push device, kept locally so "turn off on this device" removes the right one. */
const DEVICE_KEY = 'yhrm.pushDeviceId';
export function rememberPushDevice(id: string | null) {
  try {
    if (id) localStorage.setItem(DEVICE_KEY, id);
    else localStorage.removeItem(DEVICE_KEY);
  } catch {
    // storage unavailable
  }
}
export function rememberedPushDevice(): string | null {
  try {
    return localStorage.getItem(DEVICE_KEY);
  } catch {
    return null;
  }
}
