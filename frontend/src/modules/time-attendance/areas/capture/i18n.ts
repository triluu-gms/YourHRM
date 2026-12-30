import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `att-capture`: online connectors, check-in zones, ESS check-in and the review of held check-ins. */
export const CAPTURE_NS = 'att-capture';
registerNamespace(CAPTURE_NS, { vi, en });
