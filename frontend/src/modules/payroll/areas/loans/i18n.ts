import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-loans`: employee loans and advances, deduction orders (US-PAY-089..092). */
export const LOANS_NS = 'pay-loans';
registerNamespace(LOANS_NS, { vi, en });
