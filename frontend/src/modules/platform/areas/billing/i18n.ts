import { registerNamespace } from '@/shared/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `platform-billing`: catalogue, invoices, payments, trials and ownership transfers of the operator console. */
export const BILLING_NS = 'platform-billing';
registerNamespace(BILLING_NS, { vi, en });
