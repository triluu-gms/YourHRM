import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `core-master-data`: the read-only browser over the global reference data (BR-CORE-080..082), the
 * release notices (BR-CORE-087) and the exchange rates (BR-CORE-088).
 */
export const MASTER_DATA_NS = 'core-master-data';
registerNamespace(MASTER_DATA_NS, { vi, en });
/** Menu labels (`common:nav.*`). */
extendCommon({ vi: { nav: vi.nav }, en: { nav: en.nav } });
/** Problem codes of the release-notice and exchange-rate endpoints, shown by `ProblemAlert` and `useFeedback`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
