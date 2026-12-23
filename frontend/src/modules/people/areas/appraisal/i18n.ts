import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-appraisal`: appraisal cycles and my appraisals (BR-PPL-090..094). */
export const APPRAISAL_NS = 'people-appraisal';
registerNamespace(APPRAISAL_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
