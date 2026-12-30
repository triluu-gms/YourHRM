import { useEffect, useState } from 'react';
import { Alert, Button, Card, Space, Switch, Table } from 'antd';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { MESSAGING_CHANNELS, type MessagingChannel, type OptOut, type PushDevice } from './api';
import { useMyDevices, useMyOptOuts, useRemoveDevice, useSaveMyOptOuts } from './queries';
import { INTEGRATION_NS } from './i18n';
import { WebPushCard } from '../pwa';

/** The notification categories a user may switch off (mandatory notifications, e.g. security and payslips, always go). */
export const OPTIONAL_CATEGORIES = ['REMINDER', 'WORKFLOW'] as const;

const key = (o: OptOut) => `${o.channel}:${o.category}`;

/** BR-SAAS-066 (D-dev4-10): each user's own opt-outs per channel and category, and push devices. */
export function MessagingPreferencesPage() {
  const { t } = useTranslation(INTEGRATION_NS);
  const optOuts = useMyOptOuts();
  const devices = useMyDevices();
  const save = useSaveMyOptOuts();
  const remove = useRemoveDevice();
  const fb = useFeedback();
  const [off, setOff] = useState<Set<string>>(new Set());
  useEffect(() => {
    if (optOuts.data) setOff(new Set(optOuts.data.map(key)));
  }, [optOuts.data]);
  const toggle = (channel: MessagingChannel, category: string, receive: boolean) => {
    const next = new Set(off);
    const k = `${channel}:${category}`;
    if (receive) next.delete(k);
    else next.add(k);
    setOff(next);
  };
  return (
    <div>
      <PageHeader title={t('preferences.title')} subTitle={t('preferences.subTitle')} />
      <Card title={t('preferences.optOutTitle')} style={{ marginBottom: 16 }}>
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('preferences.mandatoryHelp')} />
        <Table
          rowKey="category"
          pagination={false}
          loading={optOuts.isLoading}
          dataSource={OPTIONAL_CATEGORIES.map((category) => ({ category }))}
          columns={[
            { title: t('preferences.category'), render: (_, r) => t(`preferences.categories.${r.category}`) },
            ...MESSAGING_CHANNELS.map((channel) => ({
              title: t(`messaging.channels.${channel}`),
              render: (_: unknown, r: { category: string }) => (
                <Switch
                  aria-label={`${t(`messaging.channels.${channel}`)} ${t(`preferences.categories.${r.category}`)}`}
                  checked={!off.has(`${channel}:${r.category}`)}
                  onChange={(v) => toggle(channel, r.category, v)}
                />
              ),
            })),
          ]}
        />
        <Space style={{ marginTop: 12 }}>
          <Button
            type="primary"
            loading={save.isPending}
            onClick={async () => {
              try {
                await save.mutateAsync(
                  [...off].map((k) => {
                    const [channel, category] = k.split(':');
                    return { channel: channel as MessagingChannel, category: category ?? '' };
                  }),
                );
                fb.saved();
              } catch (e) {
                fb.failed(e);
              }
            }}
          >
            {t('preferences.save')}
          </Button>
        </Space>
      </Card>
      <WebPushCard />
      <Card title={t('preferences.devicesTitle')}>
        <DataTable<PushDevice>
          data={devices.data}
          isLoading={devices.isLoading}
          error={devices.error}
          columns={[
            { title: t('preferences.platform'), dataIndex: 'platform' },
            { title: t('field.createdAt'), render: (_, r) => formatDateTime(r.createdAt) },
            { title: t('preferences.lastSeen'), render: (_, r) => formatDateTime(r.lastSeenAt) },
            {
              title: '',
              render: (_, r) => (
                <ConfirmButton size="small" danger title={t('preferences.removeConfirm')} onConfirm={() => remove.mutateAsync(r.id).catch(fb.failed)}>
                  {t('preferences.remove')}
                </ConfirmButton>
              ),
            },
          ]}
        />
      </Card>
    </div>
  );
}
