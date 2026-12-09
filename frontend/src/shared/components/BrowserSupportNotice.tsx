import { useState, type CSSProperties } from 'react';
import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';

/**
 * Supported browsers (NFR-SAAS-012, US-SAAS-057): the two latest versions of Chrome, Edge, Safari and Firefox. The
 * notice fires for any other browser, and for these four only below a floor (so users are not nagged for the few
 * weeks between a release and their auto-update). Raise the floors with each support review.
 */
export const MIN_BROWSER_VERSIONS = { chrome: 120, edge: 120, firefox: 120, safari: 17 } as const;

export type BrowserName = keyof typeof MIN_BROWSER_VERSIONS | 'other';

export interface BrowserInfo {
  name: BrowserName;
  major: number | null;
}

const major = (ua: string, re: RegExp): number | null => {
  const m = re.exec(ua);
  return m?.[1] ? Number(m[1]) : null;
};

/** Browser family and major version from a user-agent string. Chromium forks other than Edge count as `other`. */
export function detectBrowser(ua: string): BrowserInfo {
  if (/Trident\/|MSIE /.test(ua)) return { name: 'other', major: null };
  if (/OPR\/|Opera|SamsungBrowser|UCBrowser|coc_coc_browser|YaBrowser|Vivaldi/.test(ua)) return { name: 'other', major: null };
  if (/Edg(?:e|A|iOS)?\//.test(ua)) return { name: 'edge', major: major(ua, /Edg(?:e|A|iOS)?\/(\d+)/) };
  if (/Firefox\/|FxiOS\//.test(ua)) return { name: 'firefox', major: major(ua, /(?:Firefox|FxiOS)\/(\d+)/) };
  if (/Chrome\/|CriOS\//.test(ua)) return { name: 'chrome', major: major(ua, /(?:Chrome|CriOS)\/(\d+)/) };
  if (/Safari\//.test(ua) && /Version\//.test(ua)) return { name: 'safari', major: major(ua, /Version\/(\d+)/) };
  return { name: 'other', major: null };
}

export function isSupportedBrowser(info: BrowserInfo): boolean {
  if (info.name === 'other' || info.major === null) return false;
  return info.major >= MIN_BROWSER_VERSIONS[info.name];
}

const DISMISS_KEY = 'yhrm.browserNotice.dismissed';

function dismissed(): boolean {
  try {
    return globalThis.sessionStorage?.getItem(DISMISS_KEY) === '1';
  } catch {
    return false;
  }
}

/**
 * Banner telling the user their browser is not supported (US-SAAS-057). Renders nothing on a supported browser;
 * closing it hides it for the rest of the browser session.
 */
export function BrowserSupportNotice({ userAgent, style }: { userAgent?: string; style?: CSSProperties }) {
  const { t } = useTranslation();
  const [hidden, setHidden] = useState(dismissed);
  const ua = userAgent ?? globalThis.navigator?.userAgent ?? '';
  if (hidden || !ua || isSupportedBrowser(detectBrowser(ua))) return null;
  return (
    <Alert
      type="warning"
      showIcon
      banner
      closable
      role="alert"
      style={style}
      message={t('browser.unsupported')}
      description={t('browser.supported')}
      onClose={() => {
        try {
          globalThis.sessionStorage?.setItem(DISMISS_KEY, '1');
        } catch {
          // storage unavailable: hidden until the next page load
        }
        setHidden(true);
      }}
    />
  );
}
