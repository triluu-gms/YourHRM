import i18n from 'i18next';
import ICU from 'i18next-icu';
import { initReactI18next } from 'react-i18next';
import dayjs from 'dayjs';
import 'dayjs/locale/vi';
import 'dayjs/locale/en';
import utc from 'dayjs/plugin/utc';
import timezone from 'dayjs/plugin/timezone';
import localizedFormat from 'dayjs/plugin/localizedFormat';
import commonVi from './vi/common.json';
import commonEn from './en/common.json';

dayjs.extend(utc);
dayjs.extend(timezone);
dayjs.extend(localizedFormat);

/** UI languages (NFR-SAAS-013: vi default, en; never mixed). */
export type UiLanguage = 'vi' | 'en';
export const SUPPORTED_LANGUAGES: UiLanguage[] = ['vi', 'en'];
export const DISPLAY_TIME_ZONE = 'Asia/Ho_Chi_Minh';

/** `vi-VN` / `en-US` (user or tenant locale from `/me`) → UI language. */
export function toUiLanguage(locale: string | null | undefined): UiLanguage {
  return locale?.toLowerCase().startsWith('en') ? 'en' : 'vi';
}

/** The language the user picked on this browser (FE-BUG-017); wins over `/me.locale` until they sign out. */
export const LANGUAGE_STORAGE_KEY = 'yhrm.language';

export function storedLanguage(): UiLanguage | null {
  try {
    const v = globalThis.localStorage?.getItem(LANGUAGE_STORAGE_KEY);
    return v === 'vi' || v === 'en' ? v : null;
  } catch {
    return null;
  }
}

export function rememberLanguage(lang: UiLanguage | null) {
  try {
    if (lang) globalThis.localStorage?.setItem(LANGUAGE_STORAGE_KEY, lang);
    else globalThis.localStorage?.removeItem(LANGUAGE_STORAGE_KEY);
  } catch {
    // storage unavailable (private mode): the server-side locale still applies
  }
}

/** `UiLanguage` → the locale stored on the user account. */
export function toLocale(lang: UiLanguage): 'vi-VN' | 'en-US' {
  return lang === 'en' ? 'en-US' : 'vi-VN';
}

const initialLanguage: UiLanguage = storedLanguage() ?? 'vi';
dayjs.locale(initialLanguage);

void i18n
  .use(ICU)
  .use(initReactI18next)
  .init({
    resources: {
      vi: { common: commonVi },
      en: { common: commonEn },
    },
    lng: initialLanguage,
    fallbackLng: 'vi',
    supportedLngs: SUPPORTED_LANGUAGES,
    defaultNS: 'common',
    ns: ['common'],
    interpolation: { escapeValue: false },
    returnNull: false,
  });

/** Modules register their namespaces lazily. Re-registering merges (deep, overwrite), so a hot-reloaded JSON takes effect. */
export function registerNamespace(ns: string, bundles: Record<UiLanguage, Record<string, unknown>>) {
  for (const lang of SUPPORTED_LANGUAGES) {
    i18n.addResourceBundle(lang, ns, bundles[lang], true, true);
  }
}

/**
 * Modules add keys to the `common` namespace, e.g. their menu labels (`nav.*`, read by the shell with the default
 * namespace). Deep merge; existing shared keys are never overwritten.
 */
export function extendCommon(bundles: Record<UiLanguage, Record<string, unknown>>) {
  for (const lang of SUPPORTED_LANGUAGES) i18n.addResourceBundle(lang, 'common', bundles[lang], true, false);
}

/**
 * Modules add messages for their own problem codes to `common:error.<code>`, which `ProblemAlert` and
 * `useFeedback` look up. Deep merge without overwriting the shared messages.
 */
export function registerProblemMessages(bundles: Record<UiLanguage, Record<string, string>>) {
  for (const lang of SUPPORTED_LANGUAGES) i18n.addResourceBundle(lang, 'common', { error: bundles[lang] }, true, false);
}

export async function changeLanguage(lang: UiLanguage) {
  dayjs.locale(lang);
  document.documentElement.lang = lang;
  await i18n.changeLanguage(lang);
}

export default i18n;
