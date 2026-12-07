import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-formulas`: YFL formulas, lookup tables and legal values (BR-PAY-003, ADR-0008). */
export const FORMULAS_NS = 'pay-formulas';
registerNamespace(FORMULAS_NS, { vi, en });
