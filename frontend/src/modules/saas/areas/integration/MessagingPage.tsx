import { useState } from 'react';
import { Alert, Button, Checkbox, Form, Input, Select, Space, Switch, Tabs, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { MESSAGING_CHANNELS, type ChannelView, type MessageStatus, type MessageView, type MessagingChannel, type MessagingProvider } from './api';
import { useMessages, useMessagingChannels, useMessagingProviders, useSetChannelCredentials, useUpdateChannel } from './queries';
import { INTEGRATION_NS } from './i18n';

const TIME = /^([01]\d|2[0-3]):[0-5]\d$/;
const STATUSES: MessageStatus[] = ['QUEUED', 'SENT', 'DELIVERED', 'FAILED', 'SUPPRESSED'];
const statusColor = (s: MessageStatus) => (s === 'SENT' || s === 'DELIVERED' ? 'green' : s === 'FAILED' ? 'red' : s === 'SUPPRESSED' ? 'orange' : 'blue');

/** BR-SAAS-066: SMS brandname, Zalo ZNS and push channels (settings and delivery log). */
export function MessagingPage() {
  const { t } = useTranslation(INTEGRATION_NS);
  return (
    <div>
      <PageHeader title={t('messaging.title')} subTitle={t('messaging.subTitle')} />
      <Tabs
        items={[
          { key: 'channels', label: t('messaging.tabChannels'), children: <Channels /> },
          { key: 'log', label: t('messaging.tabLog'), children: <Log /> },
        ]}
      />
    </div>
  );
}

function Channels() {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const q = useMessagingChannels();
  const providers = useMessagingProviders();
  const canEdit = usePermission(P.MESSAGING_CHANNEL_UPDATE);
  const [editing, setEditing] = useState<ChannelView | null>(null);
  const [credentialsOf, setCredentialsOf] = useState<ChannelView | null>(null);
  const providerOf = (code: string) => providers.data?.find((p) => p.code === code);
  return (
    <>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('messaging.rulesHelp')} />
      <DataTable<ChannelView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        rowKey="channel"
        columns={[
          { title: t('messaging.channel'), render: (_, r) => t(`messaging.channels.${r.channel}`) },
          {
            title: t('messaging.provider'),
            render: (_, r) => {
              const p = providerOf(r.providerCode);
              return (
                <Space>
                  {p ? (i18n.language.startsWith('vi') ? p.nameVi : p.nameEn) : r.providerCode}
                  {p?.simulated ? <Tag>{t('hub.stub')}</Tag> : null}
                </Space>
              );
            },
          },
          { title: t('field.status'), render: (_, r) => <Tag color={r.enabled ? 'green' : 'default'}>{r.enabled ? t('messaging.on') : t('messaging.off')}</Tag> },
          { title: t('messaging.sender'), render: (_, r) => r.senderName ?? '—' },
          {
            title: t('hub.credentials'),
            render: (_, r) => (r.credentialsComplete ? <Tag color="green">{t('hub.credentialsSet')}</Tag> : <Tag color="orange">{t('hub.credentialsMissing')}</Tag>),
          },
          { title: t('messaging.events'), render: (_, r) => r.eventCodes.length },
          { title: t('messaging.window'), render: (_, r) => (r.channel === 'PUSH' ? '—' : `${r.windowStart.slice(0, 5)}–${r.windowEnd.slice(0, 5)}`) },
          {
            title: '',
            render: (_, r) =>
              canEdit ? (
                <Space>
                  <Button size="small" onClick={() => setEditing(r)}>
                    {t('messaging.edit')}
                  </Button>
                  <Button size="small" onClick={() => setCredentialsOf(r)}>
                    {t('hub.setCredentials')}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      {editing ? <ChannelDrawer channel={editing} providers={(providers.data ?? []).filter((p) => p.channel === editing.channel)} onClose={() => setEditing(null)} /> : null}
      {credentialsOf ? <ChannelCredentialsDrawer channel={credentialsOf} provider={providerOf(credentialsOf.providerCode)} onClose={() => setCredentialsOf(null)} /> : null}
    </>
  );
}

interface ChannelForm {
  providerCode: string;
  enabled: boolean;
  senderName?: string;
  senderRegistered: boolean;
  eventCodes: string[];
  windowStart: string;
  windowEnd: string;
}

function ChannelDrawer({ channel, providers, onClose }: { channel: ChannelView; providers: MessagingProvider[]; onClose: () => void }) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [form] = Form.useForm<ChannelForm>();
  const save = useUpdateChannel();
  const fb = useFeedback();
  const isPush = channel.channel === 'PUSH';
  const submit = async () => {
    let v: ChannelForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        channel: channel.channel,
        body: {
          providerCode: v.providerCode,
          enabled: v.enabled,
          senderName: isPush ? null : (v.senderName ?? '').trim() || null,
          senderRegistered: channel.channel === 'SMS' ? v.senderRegistered : false,
          eventCodes: v.eventCodes ?? [],
          ...(isPush ? {} : { windowStart: v.windowStart, windowEnd: v.windowEnd }),
        },
      });
      fb.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('messaging.editTitle', { channel: t(`messaging.channels.${channel.channel}`) })} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
      <Alert type={isPush ? 'warning' : 'info'} showIcon style={{ marginBottom: 16 }} message={t(isPush ? 'messaging.pushHelp' : 'messaging.smsHelp')} />
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          providerCode: channel.providerCode,
          enabled: channel.enabled,
          senderName: channel.senderName ?? '',
          senderRegistered: channel.senderRegistered,
          eventCodes: channel.eventCodes,
          windowStart: channel.windowStart.slice(0, 5),
          windowEnd: channel.windowEnd.slice(0, 5),
        }}
      >
        <Form.Item name="providerCode" label={t('messaging.provider')} rules={[{ required: true }]}>
          <Select options={providers.map((p) => ({ value: p.code, label: i18n.language.startsWith('vi') ? p.nameVi : p.nameEn }))} />
        </Form.Item>
        <Form.Item name="enabled" label={t('messaging.enabled')} valuePropName="checked">
          <Switch />
        </Form.Item>
        {!isPush ? (
          <Form.Item name="senderName" label={channel.channel === 'SMS' ? t('messaging.brandname') : t('messaging.oaId')}>
            <Input maxLength={40} />
          </Form.Item>
        ) : null}
        {channel.channel === 'SMS' ? (
          <Form.Item name="senderRegistered" valuePropName="checked">
            <Checkbox>{t('messaging.brandnameRegistered')}</Checkbox>
          </Form.Item>
        ) : null}
        <Form.Item name="eventCodes" label={t('messaging.events')} extra={t('messaging.eventsHelp')}>
          <Select mode="tags" aria-label={t('messaging.events')} tokenSeparators={[',', ' ']} />
        </Form.Item>
        {!isPush ? (
          <Space>
            <Form.Item name="windowStart" label={t('messaging.windowStart')} rules={[{ required: true, pattern: TIME, message: t('messaging.timeInvalid') }]}>
              <Input aria-label={t('messaging.windowStart')} style={{ width: 120 }} placeholder="07:00" />
            </Form.Item>
            <Form.Item name="windowEnd" label={t('messaging.windowEnd')} rules={[{ required: true, pattern: TIME, message: t('messaging.timeInvalid') }]}>
              <Input aria-label={t('messaging.windowEnd')} style={{ width: 120 }} placeholder="21:00" />
            </Form.Item>
          </Space>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

function ChannelCredentialsDrawer({ channel, provider, onClose }: { channel: ChannelView; provider?: MessagingProvider; onClose: () => void }) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [form] = Form.useForm<Record<string, string>>();
  const save = useSetChannelCredentials();
  const fb = useFeedback();
  const submit = async () => {
    const values = form.getFieldsValue();
    const filled = Object.fromEntries(Object.entries(values).filter(([, v]) => typeof v === 'string' && v.trim() !== ''));
    if (Object.keys(filled).length === 0) {
      onClose();
      return;
    }
    try {
      await save.mutateAsync({ channel: channel.channel, values: filled as Record<string, string> });
      fb.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={t('hub.credentialsTitle', { name: t(`messaging.channels.${channel.channel}`) })}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('hub.credentialsHelp')} />
      <Form form={form} layout="vertical">
        {(provider?.credentialFields ?? []).map((f) => (
          <Form.Item
            key={f.name}
            name={f.name}
            label={i18n.language.startsWith('vi') ? f.labelVi : f.labelEn}
            extra={channel.credentialFields.includes(f.name) ? t('hub.fieldSet') : f.required ? t('hub.fieldRequired') : undefined}
          >
            <Input.Password autoComplete="new-password" maxLength={2000} />
          </Form.Item>
        ))}
      </Form>
    </FormDrawer>
  );
}

function Log() {
  const { t } = useTranslation(INTEGRATION_NS);
  const [channel, setChannel] = useState<MessagingChannel | undefined>();
  const [status, setStatus] = useState<MessageStatus | undefined>();
  const q = useMessages({ channel, status });
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('messaging.channel')}
          placeholder={t('messaging.channel')}
          style={{ width: 180 }}
          value={channel}
          onChange={setChannel}
          options={MESSAGING_CHANNELS.map((c) => ({ value: c, label: t(`messaging.channels.${c}`) }))}
        />
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 180 }}
          value={status}
          onChange={setStatus}
          options={STATUSES.map((s) => ({ value: s, label: t(`messaging.status.${s}`) }))}
        />
      </Space>
      <DataTable<MessageView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), render: (_, r) => formatDateTime(r.createdAt) },
          { title: t('messaging.channel'), render: (_, r) => t(`messaging.channels.${r.channel}`) },
          { title: t('messaging.purpose'), render: (_, r) => t(`messaging.purposes.${r.purpose}`) },
          { title: t('messaging.event'), render: (_, r) => r.eventCode ?? '—' },
          { title: t('messaging.recipient'), render: (_, r) => r.recipientMasked ?? '—' },
          { title: t('field.status'), render: (_, r) => <Tag color={statusColor(r.status)}>{t(`messaging.status.${r.status}`)}</Tag> },
          {
            title: t('messaging.reason'),
            render: (_, r) =>
              r.suppressedReason
                ? t(`messaging.reasons.${r.suppressedReason}`, { defaultValue: r.suppressedReason })
                : r.notBefore && r.status === 'QUEUED'
                  ? t('messaging.waitingWindow', { at: formatDateTime(r.notBefore) })
                  : (r.lastError ?? ''),
          },
          { title: t('field.attempts'), dataIndex: 'attempts', align: 'right' },
        ]}
      />
    </>
  );
}
