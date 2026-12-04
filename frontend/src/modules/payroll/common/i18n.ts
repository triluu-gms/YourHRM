import { extendCommon, registerNamespace, registerProblemMessages } from '@/shared/i18n';
import navVi from '../i18n/vi.json';
import navEn from '../i18n/en.json';
import vi from './i18n/vi.json';
import en from './i18n/en.json';
import problemsVi from './i18n/problems.vi.json';
import problemsEn from './i18n/problems.en.json';

/** Menu labels of Payroll go to `common:nav.pay.*`; each area registers its own namespace. */
extendCommon({ vi: navVi, en: navEn });

/** Namespace `pay-common`: labels shared by Payroll areas (statuses, pickers). */
export const PAY_NS = 'pay-common';
registerNamespace(PAY_NS, { vi, en });

/** Messages for Payroll's own problem codes (`common:error.<code>`); the server's detail is shown under them. */
registerProblemMessages({ vi: problemsVi, en: problemsEn });
