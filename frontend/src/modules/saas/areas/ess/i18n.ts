import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-ess`: account and security, my privacy and former-employee access (EP-SAAS-04/06/08). */
export const ESS_NS = 'saas-ess';
registerNamespace(ESS_NS, { vi, en });
