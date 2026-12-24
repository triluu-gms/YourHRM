import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-advances`: salary advance requests, C&B and ESS (BR-PAY-090). */
export const ADVANCES_NS = 'pay-advances';
registerNamespace(ADVANCES_NS, { vi, en });
