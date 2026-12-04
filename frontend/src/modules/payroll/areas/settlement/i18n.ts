import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-settlement`: final settlements on termination, severance and the statement (EP-PAY-08). */
export const SETTLEMENT_NS = 'pay-settlement';
registerNamespace(SETTLEMENT_NS, { vi, en });
