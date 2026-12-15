import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-lifecycle`: offboarding export, legal holds, retention job, report exports and schedules (Phase 2). */
export const LIFECYCLE_NS = 'saas-lifecycle';
registerNamespace(LIFECYCLE_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
