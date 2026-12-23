import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `pay-run-control` (Payroll P2 Dev2): run scope / simulation (BR-PAY-073), reversal (BR-PAY-079), close
 * rules (BR-PAY-080) and 13th-month / Tết bonus rules (BR-PAY-070/077 P2). Its problem codes go to `common:error.*`.
 */
export const RUN_CONTROL_NS = 'pay-run-control';
registerNamespace(RUN_CONTROL_NS, { vi, en });
registerProblemMessages({ vi: vi.problem, en: en.problem });
