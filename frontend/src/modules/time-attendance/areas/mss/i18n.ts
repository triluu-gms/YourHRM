import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `att-mss` (Dev4 ta-p2): manager dashboard (BR-ATT-081), team calendar (069), business trips / WFH (070),
 * timesheet confirmation (077) and sign-off (078), escalation before the close (084).
 */
export const MSS_NS = 'att-mss';
registerNamespace(MSS_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
