import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `pay-costing`: cost allocation (BR-PAY-114), starter template (BR-PAY-011), FX policies (BR-PAY-013), net
 * scope rules (BR-PAY-021) and the pay cost estimate (BR-PAY-124).
 */
export const COSTING_NS = 'pay-costing';
registerNamespace(COSTING_NS, { vi, en });
