import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-bank-files`: bank file templates and the payment files of a run (US-PAY-099/100, BR-PAY-110). */
export const BANK_NS = 'pay-bank-files';
registerNamespace(BANK_NS, { vi, en });
