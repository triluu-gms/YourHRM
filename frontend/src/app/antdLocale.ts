import type { Locale } from 'antd/es/locale';
import viVNModule from 'antd/locale/vi_VN';
import enUSModule from 'antd/locale/en_US';

/**
 * antd's locale entry points are CommonJS. The Vite 8 (Rolldown) dev prebundle turns them into
 * `export default require_vi_VN()`, so the default import is `{ default: {...locale} }` and `ConfigProvider` falls
 * back to English ("(optional)", "Select date", "Cancel": FE-BUG-012). Unwrap as many `default` layers as there are.
 */
export function unwrapLocale(mod: unknown): Locale {
  let m = mod as { default?: unknown; locale?: string };
  for (let i = 0; i < 3 && m && !m.locale && m.default; i++) m = m.default as typeof m;
  return m as Locale;
}

export const viVN = unwrapLocale(viVNModule);
export const enUS = unwrapLocale(enUSModule);
