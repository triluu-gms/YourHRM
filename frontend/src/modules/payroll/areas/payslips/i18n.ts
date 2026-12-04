import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-payslips`: payslips of approved runs, delivery and printing (US-PAY-093..097). */
export const PAYSLIPS_NS = 'pay-payslips';
registerNamespace(PAYSLIPS_NS, { vi, en });
