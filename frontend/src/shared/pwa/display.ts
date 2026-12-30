/** Whether the ESS shell runs as the installed app (PWA standalone display mode, or iOS home-screen mode). */
export function isStandalone(): boolean {
  if (typeof window === 'undefined') return false;
  try {
    if (window.matchMedia?.('(display-mode: standalone)').matches) return true;
    if (window.matchMedia?.('(display-mode: fullscreen)').matches) return true;
  } catch {
    // matchMedia unavailable
  }
  return (window.navigator as Navigator & { standalone?: boolean }).standalone === true;
}

/** Request header naming the client; `pwa` asks the backend for the installed-app rules (payslip step-up). */
export const CLIENT_HEADER = 'X-Yhrm-Client';

/** The client headers of an API call: `X-Yhrm-Client: pwa` when installed, nothing on the web. */
export function clientHeaders(): Record<string, string> {
  return isStandalone() ? { [CLIENT_HEADER]: 'pwa' } : {};
}
