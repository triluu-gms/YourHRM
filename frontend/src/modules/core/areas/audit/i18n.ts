import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-audit`: audit log search, event detail and export (BR-CORE-093). */
export const AUDIT_NS = 'core-audit';
registerNamespace(AUDIT_NS, { vi, en });
/** Problem codes of `AuditController` / `AuditQueryService`, shown by `ProblemAlert` and `useFeedback`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
