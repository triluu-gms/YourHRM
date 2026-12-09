import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `platform-console`: tenants, commercial and platform operations pages of the operator console. */
export const CONSOLE_NS = 'platform-console';
registerNamespace(CONSOLE_NS, { vi, en });
