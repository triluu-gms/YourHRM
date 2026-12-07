import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-groups`: pay groups, pay calendars and pay-group assignment (BR-PAY-008/009/085). */
export const GROUPS_NS = 'pay-groups';
registerNamespace(GROUPS_NS, { vi, en });
