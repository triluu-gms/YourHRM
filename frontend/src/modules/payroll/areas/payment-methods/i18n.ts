import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-payment-methods`: transfer / cash / mixed pay-out of employees (BR-PAY-111). */
export const METHODS_NS = 'pay-payment-methods';
registerNamespace(METHODS_NS, { vi, en });
