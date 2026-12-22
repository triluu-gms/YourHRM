import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/p2.vi.json';
import en from './i18n/p2.en.json';

/** Namespace `core-access-p2` (Dev3 core-p2): privileged grant requests, the 202 grant outcome and SoD rules. */
export const ACCESS_P2_NS = 'core-access-p2';
registerNamespace(ACCESS_P2_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
