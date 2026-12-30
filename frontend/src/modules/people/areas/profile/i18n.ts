import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `people-profile`: emergency contacts, certificates, VNeID verification, personal data change requests. */
export const PROFILE_NS = 'people-profile';
registerNamespace(PROFILE_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
