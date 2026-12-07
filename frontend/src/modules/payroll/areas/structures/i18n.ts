import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-structures`: salary structures, pay scales and grade bands (BR-PAY-007). */
export const STRUCTURES_NS = 'pay-structures';
registerNamespace(STRUCTURES_NS, { vi, en });
