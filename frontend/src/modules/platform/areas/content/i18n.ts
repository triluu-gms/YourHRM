import { registerNamespace } from '@/shared/i18n';
import platformVi from '../../i18n/vi.json';
import platformEn from '../../i18n/en.json';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `platform-content`: legal packs, statutory templates, master data, support, platform audit, incidents, retention. */
export const CONTENT_NS = 'platform-content';
registerNamespace(CONTENT_NS, { vi, en });
// menu labels (`nav.content.*`) live in the console's `platform` namespace; merging them here keeps them available
// whichever slice's code loads first (deep merge, the console's other keys are untouched)
registerNamespace('platform', { vi: platformVi, en: platformEn });
