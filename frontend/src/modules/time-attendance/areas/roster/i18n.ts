import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';
import errorsVi from './i18n/errors.vi.json';
import errorsEn from './i18n/errors.en.json';

/** Namespace `att-roster`: rosters, roster validation, shift swaps and day swaps (Dev1 ta-p2, BR-ATT-004/017-019). */
export const ROSTER_NS = 'att-roster';
registerNamespace(ROSTER_NS, { vi, en });
// Problem codes of this area only (merged into `common:error.*`, existing keys are kept).
registerProblemMessages({ vi: errorsVi, en: errorsEn });
