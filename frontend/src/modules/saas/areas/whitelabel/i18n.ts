import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-white-label`: branding, sender domain, custom domain (BR-SAAS-029/030). */
export const WHITE_LABEL_NS = 'saas-white-label';
registerNamespace(WHITE_LABEL_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
