import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/p2.vi.json';
import en from './i18n/p2.en.json';

/** Namespace `core-notifications-p2` (Dev3 core-p2): template overrides, preferences, delivery tracking fields. */
export const NOTIFICATIONS_P2_NS = 'core-notifications-p2';
registerNamespace(NOTIFICATIONS_P2_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
