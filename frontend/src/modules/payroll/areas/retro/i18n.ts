import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-retro`: retro pay cases (truy lĩnh / truy thu) and their report (EP-PAY-08). */
export const RETRO_NS = 'pay-retro';
registerNamespace(RETRO_NS, { vi, en });
