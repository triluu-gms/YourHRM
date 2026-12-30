import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-org` (Dev1 ppl-p2): mass change, reorg runs, timeline, rehire, grade step, MSS, assignment lines. */
export const ORG_NS = 'people-org';
registerNamespace(ORG_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
