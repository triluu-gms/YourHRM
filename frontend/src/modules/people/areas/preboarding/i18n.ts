import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-preboarding`: pre-hire portal of direct hires (BR-PPL-061). */
export const PREBOARDING_NS = 'people-preboarding';
registerNamespace(PREBOARDING_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
