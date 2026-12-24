import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-people-events`: People events applied to payroll (BR-PAY-086 P2, BR-PAY-094). */
export const PEOPLE_EVENTS_NS = 'pay-people-events';
registerNamespace(PEOPLE_EVENTS_NS, { vi, en });
