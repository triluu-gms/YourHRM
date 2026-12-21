import { registerNamespace, registerProblemMessages } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `saas-billing`: subscription, usage, invoices and payments, ownership transfer and the public sign-up. */
export const BILLING_NS = 'saas-billing';
registerNamespace(BILLING_NS, { vi, en });
registerProblemMessages({ vi: vi.errors, en: en.errors });
