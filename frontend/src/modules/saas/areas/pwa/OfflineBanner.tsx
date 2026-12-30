import { Alert } from 'antd';
import { useTranslation } from 'react-i18next';
import { useOnline } from '@/shared/pwa';
import { PWA_NS } from './i18n';

/** Header widget: a compact warning while the browser is offline (no offline mode on the PWA, SAAS-P2C-12). */
export function OfflineBanner() {
  const { t } = useTranslation(PWA_NS);
  const online = useOnline();
  if (online) return null;
  return <Alert type="warning" showIcon banner role="status" message={t('offline.banner')} style={{ padding: '2px 8px' }} />;
}
