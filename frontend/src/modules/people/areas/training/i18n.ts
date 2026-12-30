import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-training`: classes, mandatory training compliance, my training (BR-PPL-100..102). */
export const TRAINING_NS = 'people-training';
registerNamespace(TRAINING_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
