import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-files`: report catalogue, statutory templates and the output file centre (EP-SAAS-07). */
export const FILES_NS = 'saas-files';
registerNamespace(FILES_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
