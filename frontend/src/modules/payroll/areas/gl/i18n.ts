import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-gl`: GL mappings, journal preview and the GL journal of a run (US-PAY-101/102, BR-PAY-113). */
export const GL_NS = 'pay-gl';
registerNamespace(GL_NS, { vi, en });
