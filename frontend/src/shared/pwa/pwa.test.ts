import { afterEach, describe, expect, it, vi } from 'vitest';
import { act, renderHook } from '@testing-library/react';
import { base64UrlToBytes, clientHeaders, installState, isStandalone, promptInstall, registerServiceWorker, resetInstallPromptForTests, useOnline, type BeforeInstallPromptEvent } from '.';

const original = window.matchMedia;
function standalone(on: boolean) {
  window.matchMedia = ((q: string) => ({ matches: on && q.includes('standalone'), media: q })) as unknown as typeof window.matchMedia;
}

afterEach(() => {
  window.matchMedia = original;
  resetInstallPromptForTests(null);
  Object.defineProperty(window.navigator, 'onLine', { configurable: true, get: () => true });
});

describe('shared/pwa', () => {
  it('names the installed app in the client header only when standalone', () => {
    standalone(false);
    expect(isStandalone()).toBe(false);
    expect(clientHeaders()).toEqual({});
    standalone(true);
    expect(clientHeaders()).toEqual({ 'X-Yhrm-Client': 'pwa' });
    expect(installState()).toBe('installed');
  });

  it('decodes a base64url VAPID key', () => {
    expect(Array.from(base64UrlToBytes('AQID_-8'))).toEqual([1, 2, 3, 255, 239]);
  });

  it('follows the online state', () => {
    const { result } = renderHook(() => useOnline());
    expect(result.current).toBe(true);
    act(() => {
      Object.defineProperty(window.navigator, 'onLine', { configurable: true, get: () => false });
      window.dispatchEvent(new Event('offline'));
    });
    expect(result.current).toBe(false);
  });

  it('offers the captured install prompt once', async () => {
    standalone(false);
    const prompt = vi.fn(async () => undefined);
    resetInstallPromptForTests({ prompt, userChoice: Promise.resolve({ outcome: 'accepted' }) } as unknown as BeforeInstallPromptEvent);
    expect(installState()).toBe('available');
    expect(await promptInstall()).toBe(true);
    expect(prompt).toHaveBeenCalledOnce();
    expect(await promptInstall()).toBe(false);
  });

  it('registers no service worker on the dev server', () => {
    const register = vi.fn(async () => ({}));
    Object.defineProperty(window.navigator, 'serviceWorker', { configurable: true, value: { register } });
    const add = vi.spyOn(window, 'addEventListener');
    registerServiceWorker({ PROD: false });
    expect(add).not.toHaveBeenCalledWith('load', expect.anything());
    registerServiceWorker({ PROD: true });
    expect(add).toHaveBeenCalledWith('load', expect.any(Function));
    add.mockRestore();
  });
});
