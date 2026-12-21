import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';
import navVi from './i18n/nav.vi.json';
import navEn from './i18n/nav.en.json';
import errorsVi from './i18n/errors.vi.json';
import errorsEn from './i18n/errors.en.json';

/**
 * Namespace `rec-hiring` (Dev4): pre-boarding, hire hand-off, referrals, cost, reports, privacy. Menu labels go to
 * `common:nav.rec.hiring.*`, problem messages to `common:error.<code>`.
 */
export const HIRING_NS = 'rec-hiring';
registerNamespace(HIRING_NS, { vi, en });
extendCommon({ vi: navVi, en: navEn });
registerProblemMessages({ vi: errorsVi, en: errorsEn });
