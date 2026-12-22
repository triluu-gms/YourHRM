import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-audit`: audit log search, event detail and export (BR-CORE-093), chain verification and retention. */
export const AUDIT_NS = 'core-audit';
registerNamespace(AUDIT_NS, { vi, en });
/** Menu labels of the audit screens (`common:nav.audit*`). */
extendCommon({ vi: { nav: vi.nav }, en: { nav: en.nav } });
/** Problem codes of `AuditController` / `AuditQueryService`, shown by `ProblemAlert` and `useFeedback`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
