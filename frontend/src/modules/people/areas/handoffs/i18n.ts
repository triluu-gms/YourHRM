import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-handoffs`: Recruitment hand-offs waiting for HR (BR-PPL-050..053). */
export const HANDOFFS_NS = 'people-handoffs';
registerNamespace(HANDOFFS_NS, { vi, en });
