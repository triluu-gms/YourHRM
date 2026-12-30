/**
 * Registers the service worker (`public/sw.js`, SAAS-P2C-12) on the production build only: the dev server's module
 * graph and HMR must not be cached, and tests run without one. `VITE_YHRM_PWA_DEV=true` registers it in dev to try
 * the PWA locally (then unregister it in the browser's devtools).
 */
export function registerServiceWorker(env: { PROD: boolean; VITE_YHRM_PWA_DEV?: string } = import.meta.env) {
  if (typeof navigator === 'undefined' || !('serviceWorker' in navigator)) return;
  if (!env.PROD && env.VITE_YHRM_PWA_DEV !== 'true') return;
  window.addEventListener('load', () => {
    navigator.serviceWorker.register('/sw.js', { scope: '/' }).catch(() => {
      // no service worker (private mode, insecure origin): the web app works the same, without install/push
    });
  });
}
