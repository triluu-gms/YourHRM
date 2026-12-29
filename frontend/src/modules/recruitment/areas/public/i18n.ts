import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `rec-public`: career site and candidate portal (NFR-REC-010: vi/en). */
export const PUBLIC_NS = 'rec-public';
registerNamespace(PUBLIC_NS, { vi, en });
