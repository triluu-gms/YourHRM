import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-runs`: payroll runs, their results and approvals, and the payslip simulation (BR-PAY-011..020). */
export const RUNS_NS = 'pay-runs';
registerNamespace(RUNS_NS, { vi, en });
