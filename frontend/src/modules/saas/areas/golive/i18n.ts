import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-golive`: the go-live dashboard (EP-SAAS-09) and the tenant operations screens (EP-SAAS-01/10). */
export const GOLIVE_NS = 'saas-golive';
registerNamespace(GOLIVE_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
