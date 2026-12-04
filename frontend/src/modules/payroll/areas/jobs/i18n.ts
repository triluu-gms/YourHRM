import { registerNamespace } from '@/shared/i18n';
import '../../common/i18n';
import vi from './i18n/vi.json';
import en from './i18n/en.json';

/** Namespace `pay-jobs`: the payroll nightly job reports. */
export const JOBS_NS = 'pay-jobs';
registerNamespace(JOBS_NS, { vi, en });
