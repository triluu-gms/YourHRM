import { Button, Popover, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { promptInstall, useInstallState } from '@/shared/pwa';
import { PWA_NS } from './i18n';

/**
 * Header widget "Install app" (SAAS-P2C-12): on Chromium the browser's install prompt captured at start-up; on iOS
 * the Add-to-Home-Screen steps; nothing once installed or where installing is not possible.
 */
export function InstallAppWidget() {
  const { t } = useTranslation(PWA_NS);
  const state = useInstallState();
  if (state === 'available') {
    return (
      <Button size="small" icon={<DownloadOutlined />} onClick={() => void promptInstall()}>
        {t('install.button')}
      </Button>
    );
  }
  if (state === 'ios') {
    return (
      <Popover
        trigger="click"
        title={t('install.iosTitle')}
        content={<Typography.Paragraph style={{ maxWidth: 280, marginBottom: 0 }}>{t('install.iosSteps')}</Typography.Paragraph>}
      >
        <Button size="small" icon={<DownloadOutlined />}>
          {t('install.button')}
        </Button>
      </Popover>
    );
  }
  return null;
}
