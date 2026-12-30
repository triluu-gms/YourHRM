import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-expense`: cash advances, expense claims, finance export (BR-PPL-110..113). */
export const EXPENSE_NS = 'people-expense';
registerNamespace(EXPENSE_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
