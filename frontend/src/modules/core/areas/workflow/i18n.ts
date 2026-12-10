import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-workflow`: `useTranslation('core-workflow')`. */
export const WORKFLOW_NS = 'core-workflow';
registerNamespace(WORKFLOW_NS, { vi, en });
/** Problem codes of the attachment endpoints (BR-CORE-054), shown by `ProblemAlert` and `useFeedback`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
