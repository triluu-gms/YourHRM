import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-checklists`: on/offboarding and transfer checklists (BR-PPL-060/062/063). */
export const CHECKLISTS_NS = 'people-checklists';
registerNamespace(CHECKLISTS_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
