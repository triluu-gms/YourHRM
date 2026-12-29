import { useState } from 'react';
import { Alert, Button, Checkbox, Form, Input, Modal, Select, Space, Tabs, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { DELIVERY_STATUSES, type DeliveryStatus, type WebhookDelivery, type WebhookEventType, type WebhookIssued, type WebhookSubscription } from './api';
import {
  useCreateWebhook,
  useDeleteWebhook,
  useDeliveries,
  useDelivery,
  useLegalEntities,
  useReplayDelivery,
  useRotateWebhookSecret,
  useTestWebhook,
  useUpdateWebhook,
  useWebhookEventTypes,
  useWebhooks,
} from './queries';
import { INTEGRATION_NS } from './i18n';

const STATUS_COLOR: Record<DeliveryStatus, string> = { PENDING: 'blue', SUCCEEDED: 'green', DEAD: 'red', CANCELLED: 'default' };

/** The label of an event type in the UI language (the code when unknown). */
export function eventLabel(types: WebhookEventType[] | undefined, code: string, lang: string): string {
  const e = types?.find((x) => x.code === code);
  if (!e) return code;
  return lang.startsWith('vi') ? e.labelVi : e.labelEn;
}

/** BR-SAAS-058: webhook subscriptions, the delivery log and the dead-letter list with replay. */
export function WebhooksPage({ initialTab }: { initialTab?: 'subscriptions' | 'deliveries' | 'dead' }) {
  const { t } = useTranslation(INTEGRATION_NS);
  const [tab, setTab] = useState(initialTab ?? 'subscriptions');
  return (
    <div>
      <PageHeader title={t('webhooks.title')} subTitle={t('webhooks.subTitle')} />
      <Tabs
        activeKey={tab}
        onChange={(k) => setTab(k as typeof tab)}
        items={[
          { key: 'subscriptions', label: t('webhooks.tabSubscriptions'), children: <Subscriptions /> },
          { key: 'deliveries', label: t('webhooks.tabDeliveries'), children: <Deliveries /> },
          { key: 'dead', label: t('webhooks.tabDead'), children: <Deliveries status="DEAD" /> },
        ]}
      />
    </div>
  );
}

function Subscriptions() {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const q = useWebhooks();
  const types = useWebhookEventTypes();
  const canEdit = usePermission(P.WEBHOOK_UPDATE);
  const [editing, setEditing] = useState<WebhookSubscription | 'new' | null>(null);
  const [issued, setIssued] = useState<WebhookIssued | null>(null);
  const update = useUpdateWebhook();
  const rotate = useRotateWebhookSecret();
  const remove = useDeleteWebhook();
  const test = useTestWebhook();
  const fb = useFeedback();
  const run = async (op: () => Promise<unknown>, done?: string) => {
    try {
      await op();
      if (done) fb.done(done);
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <>
      <PermissionGate anyOf={P.WEBHOOK_UPDATE}>
        <Button type="primary" icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setEditing('new')}>
          {t('webhooks.create')}
        </Button>
      </PermissionGate>
      <Typography.Paragraph type="secondary">{t('webhooks.signatureHelp')}</Typography.Paragraph>
      <DataTable<WebhookSubscription>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.name'), dataIndex: 'name' },
          { title: t('field.url'), render: (_, r) => <Typography.Text code>{r.url}</Typography.Text> },
          {
            title: t('field.eventTypes'),
            render: (_, r) => (
              <Space size={[4, 4]} wrap>
                {r.eventTypes.map((e) => (
                  <Tag key={e} title={e}>
                    {eventLabel(types.data, e, i18n.language)}
                  </Tag>
                ))}
              </Space>
            ),
          },
          {
            title: t('field.status'),
            render: (_, r) => <Tag color={r.status === 'ACTIVE' ? 'green' : 'orange'}>{t(`webhookStatus.${r.status}`)}</Tag>,
          },
          { title: t('field.origin'), render: (_, r) => (r.apiClientId ? t('webhooks.byApiClient') : t('webhooks.byAdmin')) },
          {
            title: '',
            render: (_, r) =>
              canEdit ? (
                <Space wrap>
                  <Button size="small" onClick={() => setEditing(r)}>
                    {t('clients.edit')}
                  </Button>
                  <Button
                    size="small"
                    onClick={() => void run(() => update.mutateAsync({ id: r.id, body: { status: r.status === 'ACTIVE' ? 'PAUSED' : 'ACTIVE' } }))}
                  >
                    {r.status === 'ACTIVE' ? t('webhooks.pause') : t('webhooks.resume')}
                  </Button>
                  <Button size="small" disabled={r.status !== 'ACTIVE'} onClick={() => void run(() => test.mutateAsync(r.id), t('webhooks.testQueued'))}>
                    {t('webhooks.test')}
                  </Button>
                  <ConfirmButton size="small" title={t('webhooks.rotateConfirm')} onConfirm={() => run(async () => setIssued(await rotate.mutateAsync(r.id)))}>
                    {t('clients.rotate')}
                  </ConfirmButton>
                  <ConfirmButton size="small" danger title={t('webhooks.deleteConfirm')} onConfirm={() => run(() => remove.mutateAsync(r.id), t('webhooks.deleted'))}>
                    {t('webhooks.delete')}
                  </ConfirmButton>
                </Space>
              ) : null,
          },
        ]}
      />
      {editing ? (
        <WebhookDrawer
          editing={editing === 'new' ? null : editing}
          types={types.data ?? []}
          onClose={() => setEditing(null)}
          onIssued={(i) => {
            setEditing(null);
            setIssued(i);
          }}
        />
      ) : null}
      {issued ? (
        <Modal open title={t('secret.title')} onOk={() => setIssued(null)} onCancel={() => setIssued(null)} cancelButtonProps={{ style: { display: 'none' } }} okText={t('secret.done')}>
          <Alert type="warning" showIcon message={t('secret.once')} style={{ marginBottom: 16 }} />
          <Typography.Paragraph>
            {t('webhooks.signingSecret')}: <Typography.Text code copyable data-testid="webhook-secret">{issued.secret}</Typography.Text>
          </Typography.Paragraph>
        </Modal>
      ) : null}
    </>
  );
}

interface WebhookForm {
  name: string;
  url: string;
  eventTypes: string[];
  legalEntityIds?: UUID[];
}

function WebhookDrawer({
  editing,
  types,
  onClose,
  onIssued,
}: {
  editing: WebhookSubscription | null;
  types: WebhookEventType[];
  onClose: () => void;
  onIssued: (i: WebhookIssued) => void;
}) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [form] = Form.useForm<WebhookForm>();
  const create = useCreateWebhook();
  const update = useUpdateWebhook();
  const les = useLegalEntities();
  const fb = useFeedback();
  const submit = async () => {
    let v: WebhookForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const body = { name: v.name.trim(), url: v.url.trim(), eventTypes: v.eventTypes, legalEntityIds: v.legalEntityIds ?? [] };
    try {
      if (editing) {
        await update.mutateAsync({ id: editing.id, body });
        fb.saved();
        onClose();
      } else {
        onIssued(await create.mutateAsync(body));
      }
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={editing ? t('clients.editTitle', { name: editing.name }) : t('webhooks.create')}
      onSubmit={() => void submit()}
      submitting={create.isPending || update.isPending}
      error={create.error ?? update.error}
    >
      <Form<WebhookForm>
        form={form}
        layout="vertical"
        initialValues={{ name: editing?.name ?? '', url: editing?.url ?? '', eventTypes: editing?.eventTypes ?? [], legalEntityIds: editing?.legalEntityIds ?? [] }}
      >
        <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: t('clients.nameRequired') }]}>
          <Input maxLength={120} />
        </Form.Item>
        <Form.Item
          name="url"
          label={t('field.url')}
          extra={t('webhooks.urlHelp')}
          rules={[{ required: true, whitespace: true, message: t('webhooks.urlRequired') }, { pattern: /^https?:\/\/\S+$/, message: t('webhooks.urlRequired') }]}
        >
          <Input maxLength={2000} placeholder="https://" />
        </Form.Item>
        <Form.Item name="eventTypes" label={t('field.eventTypes')} rules={[{ required: true, type: 'array', min: 1, message: t('webhooks.eventsRequired') }]}>
          <Checkbox.Group style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            {types.map((e) => (
              <Checkbox key={e.code} value={e.code}>
                {eventLabel(types, e.code, i18n.language)} <Typography.Text type="secondary">({e.code})</Typography.Text>
              </Checkbox>
            ))}
          </Checkbox.Group>
        </Form.Item>
        <Form.Item name="legalEntityIds" label={t('field.legalEntities')} extra={t('clients.legalEntitiesHelp')}>
          <Select
            mode="multiple"
            allowClear
            loading={les.isLoading}
            options={(les.data ?? []).map((le) => ({ value: le.id, label: `${le.code} – ${le.current?.shortName ?? le.current?.legalNameVi ?? ''}` }))}
          />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function Deliveries({ status: fixed }: { status?: DeliveryStatus }) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [status, setStatus] = useState<DeliveryStatus | undefined>(fixed);
  const q = useDeliveries({ status: fixed ?? status });
  const types = useWebhookEventTypes();
  const replay = useReplayDelivery();
  const canEdit = usePermission(P.WEBHOOK_UPDATE);
  const [open, setOpen] = useState<UUID | null>(null);
  const fb = useFeedback();
  return (
    <>
      {fixed ? (
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('webhooks.deadHelp')} />
      ) : (
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 200, marginBottom: 12 }}
          value={status}
          onChange={(v) => setStatus(v)}
          options={DELIVERY_STATUSES.map((s) => ({ value: s, label: t(`deliveryStatus.${s}`) }))}
        />
      )}
      <DataTable<WebhookDelivery>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), render: (_, r) => formatDateTime(r.createdAt) },
          { title: t('field.eventType'), render: (_, r) => eventLabel(types.data, r.eventType, i18n.language) },
          { title: t('field.status'), render: (_, r) => <Tag color={STATUS_COLOR[r.status]}>{t(`deliveryStatus.${r.status}`)}</Tag> },
          { title: t('field.attempts'), dataIndex: 'attempts', align: 'right' },
          { title: t('field.lastHttpStatus'), render: (_, r) => r.lastHttpStatus ?? r.lastError ?? '—' },
          { title: t('field.nextAttemptAt'), render: (_, r) => (r.nextAttemptAt && r.status === 'PENDING' ? formatDateTime(r.nextAttemptAt) : '—') },
          {
            title: '',
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => setOpen(r.id)}>
                  {t('webhooks.log')}
                </Button>
                {canEdit && (r.status === 'DEAD' || r.status === 'CANCELLED') ? (
                  <Button
                    size="small"
                    onClick={async () => {
                      try {
                        await replay.mutateAsync(r.id);
                        fb.done(t('webhooks.replayed'));
                        void q.refetch();
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('webhooks.replay')}
                  </Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {open ? <AttemptsModal id={open} onClose={() => setOpen(null)} /> : null}
    </>
  );
}

function AttemptsModal({ id, onClose }: { id: UUID; onClose: () => void }) {
  const { t } = useTranslation(INTEGRATION_NS);
  const q = useDelivery(id);
  return (
    <Modal open width={720} title={t('webhooks.log')} onCancel={onClose} footer={null}>
      {q.data ? (
        <Typography.Paragraph>
          <Typography.Text type="secondary">{t('webhooks.payload')}</Typography.Text>
          <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{q.data.delivery.payload}</pre>
        </Typography.Paragraph>
      ) : null}
      <DataTable
        data={q.data?.attempts}
        isLoading={q.isLoading}
        error={q.error}
        rowKey="attemptNo"
        columns={[
          { title: '#', dataIndex: 'attemptNo' },
          { title: t('field.attemptedAt'), render: (_, r) => formatDateTime(r.attemptedAt) },
          { title: t('field.lastHttpStatus'), render: (_, r) => r.httpStatus ?? '—' },
          { title: t('field.durationMs'), dataIndex: 'durationMs', align: 'right' },
          { title: t('field.error'), render: (_, r) => r.error ?? '' },
        ]}
      />
    </Modal>
  );
}
