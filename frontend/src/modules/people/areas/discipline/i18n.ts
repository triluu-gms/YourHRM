import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-discipline`: discipline, suspension, liability and rewards (BR-PPL-080..085). */
export const DISCIPLINE_NS = 'people-discipline';
registerNamespace(DISCIPLINE_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
