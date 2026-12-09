import { registerNamespace } from '@/shared/i18n';
import vi from './vi.json';
import en from './en.json';

/** Namespace `platform`: operator console shell, menu labels (`nav.*`; the content slice appends `nav.content.*`), roles. */
export const PLATFORM_NS = 'platform';
registerNamespace(PLATFORM_NS, { vi, en });
