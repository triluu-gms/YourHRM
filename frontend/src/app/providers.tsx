import { lazy, Suspense, useEffect, useMemo, useState, type ReactNode } from 'react';
import { QueryClientProvider, type QueryClient } from '@tanstack/react-query';

// Dev only and ~1.7 MB in the dev server: loaded after the app has rendered, never part of the first load.
const ReactQueryDevtools = import.meta.env.DEV
  ? lazy(() => import('@tanstack/react-query-devtools').then((m) => ({ default: m.ReactQueryDevtools })))
  : () => null;
import { App as AntApp, ConfigProvider, theme } from 'antd';
import { enUS, viVN } from './antdLocale';
import { useTranslation } from 'react-i18next';
import { yhrmTheme } from './theme';
import '@/shared/i18n';
import { changeLanguage, toUiLanguage, type UiLanguage } from '@/shared/i18n';

/**
 * Form label mark: a red "*" on required fields (E2E-CORE-PAY-001: with antd's 'optional' mode the required fields had
 * no mark at all) and the localised "(optional)" hint on the others.
 */
function RequiredMark({
  label,
  required,
  optionalText,
}: {
  label: ReactNode;
  required: boolean;
  optionalText?: string;
}) {
  const { token } = theme.useToken();
  return (
    <>
      {label}
      {required ? (
        <span aria-hidden style={{ color: token.colorError, marginInlineStart: 4 }}>
          *
        </span>
      ) : optionalText ? (
        <span style={{ color: token.colorTextDescription, marginInlineStart: 4 }}>{optionalText}</span>
      ) : null}
    </>
  );
}

export function AppProviders({ queryClient, children }: { queryClient: QueryClient; children: ReactNode }) {
  const { i18n } = useTranslation();
  const [lang, setLang] = useState<UiLanguage>(toUiLanguage(i18n.language));
  useEffect(() => {
    const handler = (l: string) => setLang(toUiLanguage(l));
    i18n.on('languageChanged', handler);
    return () => i18n.off('languageChanged', handler);
  }, [i18n]);
  const antLocale = useMemo(() => (lang === 'en' ? enUS : viVN), [lang]);

  return (
    <QueryClientProvider client={queryClient}>
      <ConfigProvider
        theme={yhrmTheme}
        locale={antLocale}
        form={{
          requiredMark: (label, { required }) => (
            <RequiredMark label={label} required={required} optionalText={antLocale.Form?.optional} />
          ),
        }}
      >
        <AntApp>{children}</AntApp>
      </ConfigProvider>
      {import.meta.env.DEV ? (
        <Suspense fallback={null}>
          <ReactQueryDevtools initialIsOpen={false} buttonPosition="bottom-left" />
        </Suspense>
      ) : null}
    </QueryClientProvider>
  );
}

export { changeLanguage };
