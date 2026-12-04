import { extendCommon } from '@/shared/i18n';
import navVi from '../i18n/vi.json';
import navEn from '../i18n/en.json';

/** Menu labels of Payroll go to `common:nav.pay.*`; each area registers its own namespace. */
extendCommon({ vi: navVi, en: navEn });
