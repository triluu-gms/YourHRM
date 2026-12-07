import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `pay-pit`: PIT reports, 05/KK and 05/QTT returns, finalisation authorisations, 08/CK commitments, residency
 * checks, withholding certificates and casual income (EP-PAY-07).
 */
export const PIT_NS = 'pay-pit';
registerNamespace(PIT_NS, { vi, en });
