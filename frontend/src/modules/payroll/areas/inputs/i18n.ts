import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-inputs`: variable payroll inputs per pay period (BR-PAY-010). */
export const INPUTS_NS = 'pay-inputs';
registerNamespace(INPUTS_NS, { vi, en });
