import { registerNamespace } from '@/shared/i18n';
import '../../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-formula-ide`: syntax highlighting, trial and version compare of formulas (BR-PAY-006). */
export const FORMULA_IDE_NS = 'pay-formula-ide';
registerNamespace(FORMULA_IDE_NS, { vi, en });
