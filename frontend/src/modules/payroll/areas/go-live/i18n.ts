import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-golive`: opening balances, golden pack verification and retention (EP-PAY-12/13). */
export const GOLIVE_NS = 'pay-golive';
registerNamespace(GOLIVE_NS, { vi, en });
