import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/**
 * Namespace `rec-candidates`: candidates, applications, pipeline, communications, talent pools and the pipeline
 * reports (Dev2). Menu labels go to `common:nav.rec.candidates.*`, problem codes to `common:error.*`.
 */
export const NS = 'rec-candidates';
registerNamespace(NS, { vi: vi.area, en: en.area });
extendCommon({ vi: { nav: vi.nav }, en: { nav: en.nav } });
registerProblemMessages({ vi: vi.errors, en: en.errors });
