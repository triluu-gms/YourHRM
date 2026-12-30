import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-analytics`: report designer, role dashboards, HR analytics (Phase 2). */
export const ANALYTICS_NS = 'saas-analytics';
registerNamespace(ANALYTICS_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
