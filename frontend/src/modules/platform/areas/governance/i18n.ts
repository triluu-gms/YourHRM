import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `platform-governance` (SaaS Phase 2): feature flags, break-glass, impersonation, tenant SSO and custom
 * domains in the operator console. Menu labels (`nav.governance.*`) are merged into the console's `platform`
 * namespace here (deep merge), so the console's own JSON files stay untouched.
 */
export const GOV_NS = 'platform-governance';
registerNamespace(GOV_NS, { vi, en });
registerNamespace('platform', { vi: { nav: vi.nav }, en: { nav: en.nav } });
