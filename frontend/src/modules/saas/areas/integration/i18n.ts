import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-integration`: API clients, webhooks, integration hub, messaging channels (Phase 2). */
export const INTEGRATION_NS = 'saas-integration';
registerNamespace(INTEGRATION_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
