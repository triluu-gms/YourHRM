import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-reorg`: restructuring packages (BR-CORE-013..015) and the org chart (BR-CORE-016). */
export const REORG_NS = 'core-reorg';
registerNamespace(REORG_NS, { vi, en });
/** Problem codes of `ReorgController` and the org-unit direct-edit guard. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
/** Menu labels read by the shell from `common`. */
extendCommon({ vi: { nav: vi.nav }, en: { nav: en.nav } });
