import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-forms`: no-code form customisation (BR-SAAS-028). */
export const FORMS_NS = 'saas-forms';
registerNamespace(FORMS_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
