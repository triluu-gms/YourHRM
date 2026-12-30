import { useEffect, useState } from 'react';
import { Alert, Button, Card, Space, Typography } from 'antd';
import { BellOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { useFeedback } from '@/shared/components';
import { currentSubscription, rememberedPushDevice, rememberPushDevice, subscribeWebPush, unsubscribeWebPush, webPushSupported } from '@/shared/pwa';
import { useRegisterWebDevice, useRemoveWebDevice, useWebPushConfig } from './queries';
import { PWA_NS } from './i18n';

/**
 * Web Push on this browser (SAAS-P2C-12, BR-SAAS-066 push channel): subscribe with the server's VAPID key and register
 * the subscription as a WEB push device, or unsubscribe and remove it. The push itself carries a generic text only.
 */
export function WebPushCard() {
  const { t } = useTranslation(PWA_NS);
  const fb = useFeedback();
  const config = useWebPushConfig();
  const register = useRegisterWebDevice();
  const remove = useRemoveWebDevice();
  const supported = webPushSupported();
  const [subscribed, setSubscribed] = useState<boolean | null>(null);
  const [problem, setProblem] = useState<string | null>(null);

  useEffect(() => {
    if (!supported) return;
    let live = true;
    currentSubscription()
      .then((s) => live && setSubscribed(!!s && !!rememberedPushDevice()))
      .catch(() => live && setSubscribed(false));
    return () => {
      live = false;
    };
  }, [supported]);

  const enable = async () => {
    setProblem(null);
    const key = config.data?.publicKey;
    if (!key) return;
    try {
      const r = await subscribeWebPush(key);
      if (!r.ok) {
        setProblem(t(`push.${r.reason === 'no-worker' ? 'noWorker' : r.reason}`));
        return;
      }
      const device = await register.mutateAsync(r.subscription);
      rememberPushDevice(device.id);
      setSubscribed(true);
      fb.done(t('push.enabled'));
    } catch (e) {
      fb.failed(e);
    }
  };

  const disable = async () => {
    setProblem(null);
    try {
      await unsubscribeWebPush();
      const id = rememberedPushDevice();
      if (id) await remove.mutateAsync(id).catch(() => undefined);
      rememberPushDevice(null);
      setSubscribed(false);
      fb.done(t('push.disabled'));
    } catch (e) {
      fb.failed(e);
    }
  };

  const c = config.data;
  return (
    <Card title={t('push.title')} style={{ marginBottom: 16 }} size="small">
      <Typography.Paragraph type="secondary">{t('push.hint')}</Typography.Paragraph>
      {!supported ? (
        <Alert type="info" showIcon message={t('push.unsupported')} />
      ) : c && !c.enabled ? (
        <Alert type="info" showIcon message={t('push.notConfigured')} />
      ) : (
        <Space direction="vertical" style={{ width: '100%' }}>
          {c && !c.channelEnabled ? <Alert type="warning" showIcon message={t('push.channelOff')} /> : null}
          <Space wrap>
            <BellOutlined />
            <Typography.Text>{subscribed ? t('push.on') : t('push.off')}</Typography.Text>
            {subscribed ? (
              <Button size="small" loading={remove.isPending} onClick={() => void disable()}>
                {t('push.disable')}
              </Button>
            ) : (
              <Button size="small" type="primary" disabled={!c?.publicKey} loading={register.isPending} onClick={() => void enable()}>
                {t('push.enable')}
              </Button>
            )}
          </Space>
          {problem ? <Alert type="warning" showIcon message={problem} /> : null}
        </Space>
      )}
    </Card>
  );
}
