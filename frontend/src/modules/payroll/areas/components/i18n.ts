import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-components`: the pay component catalogue (BR-PAY-001/002). */
export const COMPONENTS_NS = 'pay-components';
registerNamespace(COMPONENTS_NS, { vi, en });
