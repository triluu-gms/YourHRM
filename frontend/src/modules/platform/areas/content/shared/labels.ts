import { useTranslation } from 'react-i18next';
import { CONTENT_NS } from '../i18n';

/** Status labels of the content screens (`status.<CODE>` in `platform-content`), for `<StatusTag labels=…>`. */
export function useStatusLabels(): Record<string, string> {
  const { t } = useTranslation(CONTENT_NS);
  return t('status', { returnObjects: true }) as Record<string, string>;
}
