import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `att-policy`: policy sets and their effective-dated assignment (BR-ATT-083, Dev3 ta-p2). */
export const POLICY_NS = 'att-policy';
registerNamespace(POLICY_NS, { vi, en });
