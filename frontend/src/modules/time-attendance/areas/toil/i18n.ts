import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `att-toil`: time off in lieu balance, ledger, adjustment, expiry (BR-ATT-050, Dev3 ta-p2). */
export const TOIL_NS = 'att-toil';
registerNamespace(TOIL_NS, { vi, en });
