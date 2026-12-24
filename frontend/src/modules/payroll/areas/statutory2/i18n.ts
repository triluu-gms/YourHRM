import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `pay-statutory2` (Dev3 pay-p2): retro SI with interest (BR-PAY-048), SI liabilities (BR-PAY-049),
 * prior-employer income (BR-PAY-063), PIT of retro pay (BR-PAY-064) and certificate signing (BR-PAY-059 P2).
 */
export const S2_NS = 'pay-statutory2';
registerNamespace(S2_NS, { vi, en });
