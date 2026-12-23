import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `core-positions`: positions, position control and occupancy (BR-CORE-022..024). */
export const POSITIONS_NS = 'core-positions';
registerNamespace(POSITIONS_NS, { vi, en });
/** Problem codes of `PositionController`. */
registerProblemMessages({ vi: vi.errors, en: en.errors });
/** Menu label read by the shell from `common`. */
extendCommon({ vi: { nav: vi.nav }, en: { nav: en.nav } });
