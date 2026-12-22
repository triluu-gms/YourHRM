import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/p2.vi.json';
import en from './i18n/p2.en.json';

/** Namespace `core-configuration-p2` (Dev3 core-p2): company code lists, custom fields, configuration transfer. */
export const CONFIG_P2_NS = 'core-configuration-p2';
registerNamespace(CONFIG_P2_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
