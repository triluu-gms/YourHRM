import { Alert, Button, Form, Input, Space, Tag, Typography } from 'antd';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { formatDateTime } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { EventName, channelLabel } from './widgets';
import {
  unknownPlaceholders,
  useOverridePreview,
  useOverrides,
  useRevertOverride,
  useSaveOverride,
  type OverrideEntry,
  type OverrideInput,
} from './p2Api';
import { NOTIFICATIONS_P2_NS } from './p2i18n';
import { NOTIFICATIONS_NS } from './i18n';

const key = (e: OverrideEntry) => `${e.eventCode}/${e.channel}/${e.locale}`;

/** Tenant overrides of the vendor notification texts per event, channel and language (BR-CORE-071). */
export function TemplateOverridesPage() {
  const { t } = useTranslation(NOTIFICATIONS_P2_NS);
  const { t: tn } = useTranslation(NOTIFICATIONS_NS);
  const fb = useFeedback();
  const canManage = usePermission(P.NOTIFICATION_TEMPLATE_MANAGE);
  const [q, setQ] = useState('');
  const [editing, setEditing] = useState<OverrideEntry | null>(null);
  const entries = useOverrides();
  const revert = useRevertOverride();
  const rows = useMemo(
    () => (entries.data ?? []).filter((e) => !q || e.eventCode.toLowerCase().includes(q.toLowerCase())),
    [entries.data, q],
  );

  const doRevert = async (e: OverrideEntry) => {
    try {
      await revert.mutateAsync(e);
      fb.done(t('overrides.reverted'));
    } catch (err) {
      fb.failed(err);
    }
  };

  return (
    <div>
      <PageHeader title={t('overrides.title')} subTitle={t('overrides.subtitle')} />
      <Input.Search
        allowClear
        aria-label={t('overrides.search')}
        placeholder={t('overrides.search')}
        style={{ width: 320, marginBottom: 12 }}
        onChange={(e) => setQ(e.target.value)}
      />
      <DataTable<OverrideEntry>
        rowKey={key}
        data={rows}
        isLoading={entries.isLoading}
        error={entries.error}
        columns={[
          { title: t('overrides.field.event'), dataIndex: 'eventCode', render: (c: string) => <EventName code={c} /> },
          { title: t('overrides.field.channel'), dataIndex: 'channel', render: (c: string) => channelLabel(tn, c) },
          { title: t('overrides.field.locale'), dataIndex: 'locale' },
          {
            title: t('overrides.field.text'),
            key: 'text',
            render: (_, e) => (
              <Space direction="vertical" size={0}>
                <Typography.Text ellipsis={{ tooltip: e.override?.body ?? e.vendorBody }} style={{ maxWidth: 360 }}>
                  {e.override?.subject ?? e.vendorSubject ?? ''} {e.override?.body ?? e.vendorBody ?? '—'}
                </Typography.Text>
              </Space>
            ),
          },
          {
            title: t('overrides.field.source'),
            key: 'source',
            render: (_, e) =>
              e.override ? (
                <Tag color="blue" title={formatDateTime(e.override.updatedAt)}>
                  {t('overrides.tenant', { version: e.override.templateVersion })}
                </Tag>
              ) : e.vendorBody ? (
                <Tag>{t('overrides.vendor')}</Tag>
              ) : (
                <Tag color="orange">{t('overrides.missing')}</Tag>
              ),
          },
          {
            key: 'actions',
            render: (_, e) =>
              canManage ? (
                <Space>
                  <Button size="small" onClick={() => setEditing(e)}>
                    {t('overrides.edit')}
                  </Button>
                  {e.override ? (
                    <ConfirmButton size="small" title={t('overrides.revertConfirm')} onConfirm={() => doRevert(e)}>
                      {t('overrides.revert')}
                    </ConfirmButton>
                  ) : null}
                </Space>
              ) : null,
          },
        ]}
      />
      <OverrideDrawer entry={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

function OverrideDrawer({ entry, onClose }: { entry: OverrideEntry | null; onClose: () => void }) {
  const { t } = useTranslation(NOTIFICATIONS_P2_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<OverrideInput>();
  const save = useSaveOverride();
  const preview = useOverridePreview();
  const body = Form.useWatch('body', form) ?? '';
  const subject = Form.useWatch('subject', form) ?? '';
  const unknown = entry ? unknownPlaceholders(`${subject} ${body}`, entry.placeholders) : [];

  useEffect(() => {
    if (!entry) return;
    preview.reset();
    form.setFieldsValue({
      subject: entry.override?.subject ?? entry.vendorSubject ?? '',
      body: entry.override?.body ?? entry.vendorBody ?? '',
      bodyFormat: entry.override?.bodyFormat ?? entry.vendorBodyFormat ?? 'TEXT',
    });
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [entry, form]);

  if (!entry) return null;
  const sample = Object.fromEntries(entry.placeholders.map((p) => [p.name, `{${p.name}}`]));

  const submit = async () => {
    const values = await form.validateFields().catch(() => null);
    if (!values) return;
    try {
      await save.mutateAsync({ entry, body: values });
      fb.done(t('overrides.saved'));
      onClose();
    } catch {
      /* shown by the drawer */
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={`${entry.eventCode} · ${entry.channel} · ${entry.locale}`}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={640}
    >
      <Typography.Paragraph type="secondary">
        {t('overrides.placeholders')}: {['deepLink', ...entry.placeholders.map((p) => p.name)].map((n) => `{{${n}}}`).join(', ')}
      </Typography.Paragraph>
      <Form<OverrideInput> form={form} layout="vertical">
        {entry.channel === 'EMAIL' ? (
          <Form.Item name="subject" label={t('overrides.field.subject')}>
            <Input maxLength={300} />
          </Form.Item>
        ) : (
          <Form.Item name="subject" label={t('overrides.field.title')}>
            <Input maxLength={300} />
          </Form.Item>
        )}
        <Form.Item name="body" label={t('overrides.field.body')} rules={[{ required: true, message: t('overrides.bodyRequired') }]}>
          <Input.TextArea rows={8} />
        </Form.Item>
        <Form.Item name="bodyFormat" hidden>
          <Input />
        </Form.Item>
      </Form>
      {unknown.length ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('overrides.unknownPlaceholders', { names: unknown.join(', ') })} />
      ) : null}
      <Button onClick={() => preview.mutate({ entry, body: { ...form.getFieldsValue(), sample } })} loading={preview.isPending}>
        {t('overrides.preview')}
      </Button>
      {preview.data ? (
        <div style={{ marginTop: 12, padding: 12, border: '1px solid #eee' }} data-testid="override-preview">
          <Typography.Text strong>{preview.data.subject}</Typography.Text>
          <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{preview.data.body}</Typography.Paragraph>
        </div>
      ) : null}
      {preview.error ? <Alert type="error" message={t('overrides.previewFailed')} style={{ marginTop: 12 }} /> : null}
    </FormDrawer>
  );
}
