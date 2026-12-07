import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { QueryClientProvider, type QueryClient } from '@tanstack/react-query';
import { ReactQueryDevtools } from '@tanstack/react-query-devtools';
import { App as AntApp, ConfigProvider, theme } from 'antd';
import viVN from 'antd/locale/vi_VN';
import enUS from 'antd/locale/en_US';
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
      {import.meta.env.DEV ? <ReactQueryDevtools initialIsOpen={false} buttonPosition="bottom-left" /> : null}
    </QueryClientProvider>
  );
}

export { changeLanguage };
