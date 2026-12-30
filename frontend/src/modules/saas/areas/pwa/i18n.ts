import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-pwa`: install prompt, Web Push on this device, offline banner (SAAS-P2C-12). */
export const PWA_NS = 'saas-pwa';
registerNamespace(PWA_NS, { vi, en });
