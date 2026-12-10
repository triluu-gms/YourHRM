import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-imports`: the import engine screens (BR-CORE-110..112/114). */
export const IMPORTS_NS = 'core-imports';
registerNamespace(IMPORTS_NS, { vi, en });
/** Problem codes of `ImportController`, shown by `ProblemAlert` and `useFeedback`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
