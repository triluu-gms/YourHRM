import { extendCommon } from '@/shared/i18n';
import navVi from './i18n/vi.json';
import navEn from './i18n/en.json';

/** Menu labels of the SaaS module go to `common:nav.saas.<slice>.*`; each area registers its own namespace. */
extendCommon({ vi: navVi, en: navEn });
