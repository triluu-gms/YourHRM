import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';
import problemsVi from './i18n/problems.vi.json';
import problemsEn from './i18n/problems.en.json';

/** Namespace `saas-privacy`: DPO workspace, tenant security administration and support access (EP-SAAS-03/04/06). */
export const PRIVACY_NS = 'saas-privacy';
registerNamespace(PRIVACY_NS, { vi, en });

/** Messages for the problem codes of the privacy, identity and support endpoints (`common:error.<code>`). */
registerProblemMessages({ vi: problemsVi, en: problemsEn });
