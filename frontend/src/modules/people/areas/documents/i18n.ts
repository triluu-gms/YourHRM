import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-documents`: document repository, legal hold, retention, e-signature, HR letters, templates. */
export const DOCUMENTS_NS = 'people-documents';
registerNamespace(DOCUMENTS_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
