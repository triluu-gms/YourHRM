import type { ComponentType } from 'react';
import { InstallAppWidget } from './InstallAppWidget';
import { OfflineBanner } from './OfflineBanner';
import './i18n';

/**
 * The ESS shell as a PWA (SAAS-P2C-12): header widgets (offline banner, "Install app") and the Web Push card of the
 * messaging preferences page. Manifest, icons and the service worker live in `frontend/public`; display mode, install
 * prompt, online state and push helpers in `shared/pwa`.
 */
export const pwaHeaderWidgets: ComponentType[] = [OfflineBanner, InstallAppWidget];
export { WebPushCard } from './WebPushCard';
