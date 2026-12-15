import { useState } from 'react';
import { Alert, Button, Checkbox, DatePicker, Form, Input, InputNumber, Modal, Radio, Select, Space, Tag, Typography } from 'antd';
import { KeyOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import type { ApiClientKind, ApiClientView, ApiScope, Issued } from './api';
import {
  useApiClients,
  useApiScopes,
  useApiUsage,
  useCreateApiClient,
  useLegalEntities,
  useRevokeApiClient,
  useRotateApiClient,
  useUpdateApiClient,
} from './queries';
import { INTEGRATION_NS } from './i18n';

interface ClientForm {
  name: string;
  description?: string;
  kind: ApiClientKind;
  scopes: string[];
  legalEntityIds?: UUID[];
  rateLimitPerMinute?: number | null;
  dailyQuota?: number | null;
  expiresAt?: Dayjs | null;
}

/** The label of a scope in the UI language. */

/** Scopes that open personal data or pay amounts (D-dev4-03): the form warns before they are granted. */
export const SENSITIVE_SCOPES = ['personal_data:read', 'pay_data:read'];
export function scopeLabel(s: ApiScope | undefined, code: string, lang: string): string {
  if (!s) return code;
  return lang.startsWith('vi') ? s.labelVi : s.labelEn;
}

/** BR-SAAS-056: the tenant's API keys and OAuth client-credentials clients (create, rotate, revoke, usage). */
export function ApiClientsPage() {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const q = useApiClients();
  const scopes = useApiScopes();
  const canEdit = usePermission(P.API_CLIENT_UPDATE);
  const [editing, setEditing] = useState<ApiClientView | 'new' | null>(null);
  const [issued, setIssued] = useState<Issued | null>(null);
  const [revoking, setRevoking] = useState<ApiClientView | null>(null);
  const [usageOf, setUsageOf] = useState<ApiClientView | null>(null);
  const rotate = useRotateApiClient();
  const fb = useFeedback();
  const byCode = new Map((scopes.data ?? []).map((s) => [s.code, s]));

  const doRotate = async (v: ApiClientView, immediate: boolean) => {
    try {
      setIssued(await rotate.mutateAsync({ id: v.client.id, immediate }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('clients.title')}
        subTitle={t('clients.subTitle')}
        extra={
          <PermissionGate anyOf={P.API_CLIENT_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('clients.create')}
            </Button>
          </PermissionGate>
        }
      />
      <Typography.Paragraph type="secondary">
        {t('clients.docs')} <code>/api/public/v1/openapi.json</code>
      </Typography.Paragraph>
      <DataTable<ApiClientView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        rowKey={(r) => r.client.id}
        columns={[
          {
            title: t('field.name'),
            render: (_, r) => (
              <Space direction="vertical" size={0}>
                <Typography.Text strong>{r.client.name}</Typography.Text>
                <Typography.Text type="secondary" copyable>
                  {r.client.clientId}
                </Typography.Text>
              </Space>
            ),
          },
          { title: t('field.kind'), render: (_, r) => t(`kind.${r.client.kind}`) },
          {
            title: t('field.scopes'),
            render: (_, r) => (
              <Space size={[4, 4]} wrap>
                {r.client.scopes.map((s) => (
                  <Tag key={s} title={s}>
                    {scopeLabel(byCode.get(s), s, i18n.language)}
                  </Tag>
                ))}
              </Space>
            ),
          },
          {
            title: t('field.status'),
            render: (_, r) =>
              r.client.status === 'REVOKED' ? (
                <Tag color="red">{t('status.REVOKED')}</Tag>
              ) : r.expired ? (
                <Tag color="orange">{t('status.EXPIRED')}</Tag>
              ) : (
                <Tag color="green">{t('status.ACTIVE')}</Tag>
              ),
          },
          {
            title: t('field.secret'),
            render: (_, r) => (r.client.secretLast4 ? <code>…{r.client.secretLast4}</code> : <Tag>{t('clients.heldInKeycloak')}</Tag>),
          },
          { title: t('field.requestsToday'), align: 'right', render: (_, r) => formatNumber(r.requestsToday) },
          { title: t('field.requests30d'), align: 'right', render: (_, r) => formatNumber(r.requests30d) },
          { title: t('field.lastUsedAt'), render: (_, r) => (r.lastUsedAt ? formatDateTime(r.lastUsedAt) : '—') },
          {
            title: '',
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => setUsageOf(r)}>
                  {t('clients.usage')}
                </Button>
                {canEdit && r.client.status === 'ACTIVE' ? (
                  <>
                    <Button size="small" onClick={() => setEditing(r)}>
                      {t('clients.edit')}
                    </Button>
                    <ConfirmButton size="small" icon={<KeyOutlined />} title={t('clients.rotateConfirm')} onConfirm={() => doRotate(r, false)}>
                      {t('clients.rotate')}
                    </ConfirmButton>
                    <ConfirmButton size="small" title={t('clients.rotateNowConfirm')} onConfirm={() => doRotate(r, true)}>
                      {t('clients.rotateNow')}
                    </ConfirmButton>
                    <Button size="small" danger onClick={() => setRevoking(r)}>
                      {t('clients.revoke')}
                    </Button>
                  </>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {editing ? (
        <ClientDrawer
          editing={editing === 'new' ? null : editing}
          scopes={scopes.data ?? []}
          onClose={() => setEditing(null)}
          onIssued={(i) => {
            setEditing(null);
            setIssued(i);
          }}
        />
      ) : null}
      {issued ? <SecretModal issued={issued} onClose={() => setIssued(null)} /> : null}
      {revoking ? <RevokeModal client={revoking} onClose={() => setRevoking(null)} /> : null}
      {usageOf ? <UsageModal client={usageOf} onClose={() => setUsageOf(null)} /> : null}
    </div>
  );
}

function ClientDrawer({
  editing,
  scopes,
  onClose,
  onIssued,
}: {
  editing: ApiClientView | null;
  scopes: ApiScope[];
  onClose: () => void;
  onIssued: (i: Issued) => void;
}) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [form] = Form.useForm<ClientForm>();
  const create = useCreateApiClient();
  const update = useUpdateApiClient();
  const les = useLegalEntities();
  const fb = useFeedback();
  const c = editing?.client;
  const chosen = Form.useWatch('scopes', form) ?? [];
  const sensitive = chosen.filter((x) => SENSITIVE_SCOPES.includes(x));
  const submit = async () => {
    let v: ClientForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const body = {
      name: v.name.trim(),
      description: v.description?.trim() || null,
      scopes: v.scopes,
      legalEntityIds: v.legalEntityIds ?? [],
      rateLimitPerMinute: v.rateLimitPerMinute ?? null,
      dailyQuota: v.dailyQuota ?? null,
      expiresAt: v.expiresAt ? v.expiresAt.endOf('day').toISOString() : null,
    };
    try {
      if (c) {
        await update.mutateAsync({ id: c.id, body });
        fb.saved();
        onClose();
      } else {
        onIssued(await create.mutateAsync({ ...body, kind: v.kind }));
      }
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={c ? t('clients.editTitle', { name: c.name }) : t('clients.createTitle')}
      onSubmit={() => void submit()}
      submitting={create.isPending || update.isPending}
      error={create.error ?? update.error}
    >
      <Form<ClientForm>
        form={form}
        layout="vertical"
        initialValues={{
          name: c?.name ?? '',
          description: c?.description ?? '',
          kind: c?.kind ?? 'API_KEY',
          scopes: c?.scopes ?? [],
          legalEntityIds: c?.legalEntityIds ?? [],
          rateLimitPerMinute: c?.rateLimitPerMinute ?? null,
          dailyQuota: c?.dailyQuota ?? null,
          expiresAt: c?.expiresAt ? dayjs(c.expiresAt) : null,
        }}
      >
        <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: t('clients.nameRequired') }, { max: 120 }]}>
          <Input maxLength={120} />
        </Form.Item>
        <Form.Item name="description" label={t('field.description')}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
        <Form.Item name="kind" label={t('field.kind')} extra={t('clients.kindHelp')}>
          <Radio.Group disabled={!!c}>
            <Radio value="API_KEY">{t('kind.API_KEY')}</Radio>
            <Radio value="OAUTH_CLIENT">{t('kind.OAUTH_CLIENT')}</Radio>
          </Radio.Group>
        </Form.Item>
        <Form.Item name="scopes" label={t('field.scopes')} rules={[{ required: true, type: 'array', min: 1, message: t('clients.scopesRequired') }]}>
          <Checkbox.Group style={{ display: 'flex', flexDirection: 'column', gap: 4 }}>
            {scopes.map((s) => (
              <Checkbox key={s.code} value={s.code}>
                {scopeLabel(s, s.code, i18n.language)} <Typography.Text type="secondary">({s.code})</Typography.Text>
              </Checkbox>
            ))}
          </Checkbox.Group>
        </Form.Item>
        {sensitive.length > 0 ? (
          <Alert type="warning" showIcon style={{ marginBottom: 16 }} data-testid="sensitive-scope-warning" message={t('clients.sensitiveScopes', { list: sensitive.join(', ') })} />
        ) : null}
        <Form.Item name="legalEntityIds" label={t('field.legalEntities')} extra={t('clients.legalEntitiesHelp')}>
          <Select
            mode="multiple"
            allowClear
            loading={les.isLoading}
            options={(les.data ?? []).map((le) => ({ value: le.id, label: `${le.code} – ${le.current?.shortName ?? le.current?.legalNameVi ?? ''}` }))}
          />
        </Form.Item>
        <Space size="large">
          <Form.Item name="rateLimitPerMinute" label={t('field.rateLimitPerMinute')} extra={t('clients.defaultHelp')}>
            <InputNumber min={1} max={100000} />
          </Form.Item>
          <Form.Item name="dailyQuota" label={t('field.dailyQuota')}>
            <InputNumber min={1} max={10000000} />
          </Form.Item>
        </Space>
        <Form.Item name="expiresAt" label={t('field.expiresAt')}>
          <DatePicker disabledDate={(d) => d.isBefore(dayjs(), 'day')} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function SecretModal({ issued, onClose }: { issued: Issued; onClose: () => void }) {
  const { t } = useTranslation(INTEGRATION_NS);
  return (
    <Modal open title={t('secret.title')} onOk={onClose} onCancel={onClose} cancelButtonProps={{ style: { display: 'none' } }} okText={t('secret.done')}>
      <Alert type="warning" showIcon message={t('secret.once')} style={{ marginBottom: 16 }} />
      <Typography.Paragraph>
        {t('field.clientId')}: <Typography.Text code copyable>{issued.clientId}</Typography.Text>
      </Typography.Paragraph>
      {issued.apiKey ? (
        <Typography.Paragraph>
          {t('secret.apiKey')}: <Typography.Text code copyable data-testid="issued-secret">{issued.apiKey}</Typography.Text>
        </Typography.Paragraph>
      ) : (
        <Typography.Paragraph>
          {t('secret.clientSecret')}: <Typography.Text code copyable data-testid="issued-secret">{issued.secret}</Typography.Text>
        </Typography.Paragraph>
      )}
      <Typography.Paragraph type="secondary">{issued.apiKey ? t('secret.keyUsage') : t('secret.oauthUsage')}</Typography.Paragraph>
    </Modal>
  );
}

function RevokeModal({ client, onClose }: { client: ApiClientView; onClose: () => void }) {
  const { t } = useTranslation(INTEGRATION_NS);
  const [reason, setReason] = useState('');
  const revoke = useRevokeApiClient();
  const fb = useFeedback();
  const submit = async () => {
    try {
      await revoke.mutateAsync({ id: client.client.id, reason: reason.trim() });
      fb.done(t('clients.revoked'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={t('clients.revokeTitle', { name: client.client.name })}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={t('clients.revoke')}
      okButtonProps={{ danger: true, disabled: !reason.trim(), loading: revoke.isPending }}
    >
      <Typography.Paragraph>{t('clients.revokeHelp')}</Typography.Paragraph>
      {revoke.error ? <ProblemAlert error={revoke.error} style={{ marginBottom: 12 }} /> : null}
      <Input.TextArea aria-label={t('field.reason')} placeholder={t('field.reason')} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} />
    </Modal>
  );
}

function UsageModal({ client, onClose }: { client: ApiClientView; onClose: () => void }) {
  const { t } = useTranslation(INTEGRATION_NS);
  const q = useApiUsage(client.client.id);
  return (
    <Modal open width={640} title={t('clients.usageTitle', { name: client.client.name })} onCancel={onClose} footer={null}>
      <DataTable
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        rowKey="date"
        columns={[
          { title: t('field.date'), dataIndex: 'date' },
          { title: t('field.requests'), dataIndex: 'requests', align: 'right' },
          { title: t('field.errors'), dataIndex: 'errors', align: 'right' },
          { title: t('field.throttled'), dataIndex: 'throttled', align: 'right' },
        ]}
      />
    </Modal>
  );
}
