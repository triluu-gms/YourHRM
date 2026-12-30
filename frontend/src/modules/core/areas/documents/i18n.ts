import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-documents`: the document library and the template registry. */
export const DOCUMENTS_NS = 'core-documents';
registerNamespace(DOCUMENTS_NS, { vi, en });
/** Menu labels (`common:nav.documentRetention`). */
extendCommon({ vi: { nav: vi.nav }, en: { nav: en.nav } });
/** Problem codes of `DocumentTemplateController` / `DocumentTemplateService`, shown by `ProblemAlert` and `useFeedback`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
