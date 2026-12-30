import { useSyncExternalStore } from 'react';
import { isStandalone } from './display';

/** Chromium's install prompt event (not in the DOM typings). */
export interface BeforeInstallPromptEvent extends Event {
  prompt(): Promise<void>;
  userChoice: Promise<{ outcome: 'accepted' | 'dismissed'; platform?: string }>;
}

let deferred: BeforeInstallPromptEvent | null = null;
let installed = false;
const listeners = new Set<() => void>();
const emit = () => listeners.forEach((l) => l());

/**
 * Captures `beforeinstallprompt` (fired once, early, before React mounts) so the shell can offer "Install app" later,
 * and notices `appinstalled`. Called once from `main.tsx`.
 */
export function captureInstallPrompt() {
  if (typeof window === 'undefined') return;
  window.addEventListener('beforeinstallprompt', (e) => {
    e.preventDefault();
    deferred = e as BeforeInstallPromptEvent;
    emit();
  });
  window.addEventListener('appinstalled', () => {
    deferred = null;
    installed = true;
    emit();
  });
}

export type InstallState = 'installed' | 'available' | 'ios' | 'unavailable';

/** iOS Safari has no install prompt: the user adds the app through Share → Add to Home Screen. */
function isIos(): boolean {
  const ua = typeof navigator === 'undefined' ? '' : navigator.userAgent;
  return /iPad|iPhone|iPod/.test(ua) || (/Macintosh/.test(ua) && typeof navigator !== 'undefined' && navigator.maxTouchPoints > 1);
}

export function installState(): InstallState {
  if (installed || isStandalone()) return 'installed';
  if (deferred) return 'available';
  if (isIos()) return 'ios';
  return 'unavailable';
}

/** Shows the browser's install dialog; resolves with the user's choice (false when no prompt is available). */
export async function promptInstall(): Promise<boolean> {
  const e = deferred;
  if (!e) return false;
  deferred = null;
  await e.prompt();
  const choice = await e.userChoice;
  emit();
  return choice.outcome === 'accepted';
}

export function useInstallState(): InstallState {
  return useSyncExternalStore(
    (l) => {
      listeners.add(l);
      return () => listeners.delete(l);
    },
    installState,
    () => 'unavailable' as InstallState,
  );
}

/** Test hook: forget the captured prompt. */
export function resetInstallPromptForTests(e: BeforeInstallPromptEvent | null = null) {
  deferred = e;
  installed = false;
  emit();
}
