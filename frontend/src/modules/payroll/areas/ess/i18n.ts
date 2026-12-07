import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import '../payslips/i18n';
import '../loans/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-ess`: the employee's own payslips, PIT and loans (US-PAY-090/094/095/098, US-PAY-076/079). */
export const PAY_ESS_NS = 'pay-ess';
registerNamespace(PAY_ESS_NS, { vi, en });
