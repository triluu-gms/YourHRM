import { extendCommon, registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `rec-selection`: interviews, scorecards, assessments, offers and their reports (Dev3 area). */
export const NS = 'rec-selection';
registerNamespace(NS, { vi, en });
/** Menu labels `common:nav.rec.selection.*` (only this area's keys, so the four areas never collide). */
extendCommon({ vi: { nav: { rec: { selection: vi.nav } } }, en: { nav: { rec: { selection: en.nav } } } });
