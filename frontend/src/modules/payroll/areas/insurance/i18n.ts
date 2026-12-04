import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-insurance`: SI contribution history, VSS declarations and the C12-TS reconciliation (BR-PAY-047). */
export const INSURANCE_NS = 'pay-insurance';
registerNamespace(INSURANCE_NS, { vi, en });
