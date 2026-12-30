import { useState } from 'react';
import { Alert, Button, Form, Input, Modal, Select, Space, Switch, Tabs, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import type { TFunction } from 'i18next';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import type { ConnectionView, Connector, ConnectorField, RunView } from './api';
import {
  useAssessTransfer,
  useConnections,
  useConnectors,
  useCreateConnection,
  useDeleteConnection,
  useRetryRun,
  useRunConnection,
  useRuns,
  useSetCredentials,
  useTestConnection,
  useUpdateConnection,
} from './queries';
import { INTEGRATION_NS } from './i18n';

const fieldLabel = (f: ConnectorField, lang: string) => (lang.startsWith('vi') ? f.labelVi : f.labelEn);
const connectorName = (c: Connector | undefined, lang: string, fallback: string) => (c ? (lang.startsWith('vi') ? c.nameVi : c.nameEn) : fallback);

/** D-dev4-15: the run was queued for the integration worker, or it ended (stub answers in tests / older servers). */
function reportRun(run: RunView, t: TFunction<'saas-integration'>, fb: ReturnType<typeof useFeedback>, ok: string) {
  if (run.status === 'RUNNING') fb.done(t('hub.queued'));
  else if (run.status === 'SUCCEEDED') fb.done(ok);
  else fb.failed(new Error(run.error ?? t('hub.testFailed')));
}

/** Parses the JSON input of a manual run; null when it is not a JSON object. */
export function parseInput(text: string): Record<string, unknown> | null {
  if (!text.trim()) return {};
  try {
    const v: unknown = JSON.parse(text);
    return v && typeof v === 'object' && !Array.isArray(v) ? (v as Record<string, unknown>) : null;
  } catch {
    return null;
  }
}

/** BR-SAAS-068: the integration hub (connectors, connections, credentials, runs). */
export function IntegrationsPage() {
  const { t } = useTranslation(INTEGRATION_NS);
  return (
    <div>
      <PageHeader title={t('hub.title')} subTitle={t('hub.subTitle')} />
      <Tabs
        items={[
          { key: 'connections', label: t('hub.tabConnections'), children: <Connections /> },
          { key: 'runs', label: t('hub.tabRuns'), children: <Runs /> },
        ]}
      />
    </div>
  );
}

function Connections() {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const q = useConnections();
  const connectors = useConnectors();
  const canEdit = usePermission(P.INTEGRATION_UPDATE);
  const [creating, setCreating] = useState(false);
  const [credentialsOf, setCredentialsOf] = useState<ConnectionView | null>(null);
  const [runOf, setRunOf] = useState<ConnectionView | null>(null);
  const [assessOf, setAssessOf] = useState<ConnectionView | null>(null);
  const update = useUpdateConnection();
  const remove = useDeleteConnection();
  const test = useTestConnection();
  const fb = useFeedback();
  const byCode = new Map((connectors.data ?? []).map((c) => [c.code, c]));
  return (
    <>
      <PermissionGate anyOf={P.INTEGRATION_UPDATE}>
        <Button type="primary" icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setCreating(true)}>
          {t('hub.create')}
        </Button>
      </PermissionGate>
      <DataTable<ConnectionView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.name'), dataIndex: 'name' },
          {
            title: t('hub.connector'),
            render: (_, r) => (
              <Space>
                {connectorName(byCode.get(r.connectorCode), i18n.language, r.connectorName)}
                {r.stub ? <Tag>{t('hub.stub')}</Tag> : null}
                {r.dataResidency === 'OUTSIDE_VN' ? (
                  <Tag color={r.transferAssessmentRequired ? 'orange' : 'blue'} title={r.transferAssessmentRef ?? undefined}>
                    {r.transferAssessmentRequired ? t('hub.assessmentRequired') : t('hub.assessed')}
                  </Tag>
                ) : null}
              </Space>
            ),
          },
          {
            title: t('hub.credentials'),
            render: (_, r) => (r.credentialsComplete ? <Tag color="green">{t('hub.credentialsSet')}</Tag> : <Tag color="orange">{t('hub.credentialsMissing')}</Tag>),
          },
          { title: t('field.status'), render: (_, r) => <Tag color={r.status === 'ACTIVE' ? 'green' : 'default'}>{t(`connectionStatus.${r.status}`)}</Tag> },
          {
            title: t('hub.lastRun'),
            render: (_, r) =>
              r.lastRunAt ? (
                <Space>
                  <Tag color={r.lastRunStatus === 'SUCCEEDED' ? 'green' : 'red'}>{t(`runStatus.${r.lastRunStatus ?? 'FAILED'}`)}</Tag>
                  {formatDateTime(r.lastRunAt)}
                </Space>
              ) : (
                '—'
              ),
          },
          {
            title: '',
            render: (_, r) =>
              canEdit ? (
                <Space wrap>
                  <Button size="small" onClick={() => setCredentialsOf(r)}>
                    {t('hub.setCredentials')}
                  </Button>
                  {r.transferAssessmentRequired ? (
                    <Button size="small" type="primary" ghost onClick={() => setAssessOf(r)}>
                      {t('hub.recordAssessment')}
                    </Button>
                  ) : null}
                  <Button
                    size="small"
                    disabled={!!r.transferAssessmentRequired}
                    onClick={async () => {
                      try {
                        reportRun(await test.mutateAsync(r.id), t, fb, t('hub.testOk'));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('hub.test')}
                  </Button>
                  <Button size="small" disabled={r.status !== 'ACTIVE'} onClick={() => setRunOf(r)}>
                    {t('hub.run')}
                  </Button>
                  <Button
                    size="small"
                    disabled={r.status !== 'ACTIVE' && !!r.transferAssessmentRequired}
                    onClick={() => void update.mutateAsync({ id: r.id, body: { status: r.status === 'ACTIVE' ? 'DISABLED' : 'ACTIVE' } }).catch(fb.failed)}
                  >
                    {r.status === 'ACTIVE' ? t('hub.disable') : t('hub.enable')}
                  </Button>
                  <ConfirmButton size="small" danger title={t('hub.deleteConfirm')} onConfirm={() => remove.mutateAsync(r.id).catch(fb.failed)}>
                    {t('webhooks.delete')}
                  </ConfirmButton>
                </Space>
              ) : null,
          },
        ]}
      />
      {creating ? <CreateDrawer connectors={connectors.data ?? []} onClose={() => setCreating(false)} /> : null}
      {credentialsOf ? <CredentialsDrawer connection={credentialsOf} connector={byCode.get(credentialsOf.connectorCode)} onClose={() => setCredentialsOf(null)} /> : null}
      {assessOf ? <AssessmentModal connection={assessOf} onClose={() => setAssessOf(null)} /> : null}
      {runOf ? <RunModal connection={runOf} connector={byCode.get(runOf.connectorCode)} onClose={() => setRunOf(null)} /> : null}
    </>
  );
}

function CreateDrawer({ connectors, onClose }: { connectors: Connector[]; onClose: () => void }) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [form] = Form.useForm<{ connectorCode: string; name: string; alertOnFailure: boolean; config: Record<string, string> }>();
  const code = Form.useWatch('connectorCode', form);
  const connector = connectors.find((c) => c.code === code);
  const create = useCreateConnection();
  const fb = useFeedback();
  const submit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({ connectorCode: v.connectorCode, name: v.name.trim(), alertOnFailure: v.alertOnFailure, config: v.config ?? {} });
      fb.created();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('hub.create')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form form={form} layout="vertical" initialValues={{ alertOnFailure: true }}>
        <Form.Item name="connectorCode" label={t('hub.connector')} rules={[{ required: true, message: t('hub.connectorRequired') }]}>
          <Select options={connectors.map((c) => ({ value: c.code, label: `${connectorName(c, i18n.language, c.code)} (${c.vendor})` }))} />
        </Form.Item>
        <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: t('clients.nameRequired') }]}>
          <Input maxLength={120} />
        </Form.Item>
        {connector?.configFields.map((f) => (
          <Form.Item key={f.name} name={['config', f.name]} label={fieldLabel(f, i18n.language)} rules={f.required ? [{ required: true, whitespace: true }] : []}>
            <Input maxLength={200} />
          </Form.Item>
        ))}
        <Form.Item name="alertOnFailure" label={t('hub.alertOnFailure')} valuePropName="checked">
          <Switch />
        </Form.Item>
        {connector?.dataResidency === 'OUTSIDE_VN' ? (
          <Alert type="warning" showIcon style={{ marginBottom: 12 }} data-testid="outside-vn-warning" message={t('hub.outsideVnHelp')} />
        ) : null}
        {connector?.stub ? <Alert type="info" showIcon message={t('hub.stubHelp')} /> : null}
      </Form>
    </FormDrawer>
  );
}

function CredentialsDrawer({ connection, connector, onClose }: { connection: ConnectionView; connector?: Connector; onClose: () => void }) {
  const { t, i18n } = useTranslation(INTEGRATION_NS);
  const [form] = Form.useForm<Record<string, string>>();
  const save = useSetCredentials();
  const fb = useFeedback();
  const submit = async () => {
    const values = form.getFieldsValue();
    const filled = Object.fromEntries(Object.entries(values).filter(([, v]) => typeof v === 'string' && v.trim() !== ''));
    if (Object.keys(filled).length === 0) {
      onClose();
      return;
    }
    try {
      await save.mutateAsync({ id: connection.id, values: filled as Record<string, string> });
      fb.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('hub.credentialsTitle', { name: connection.name })} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('hub.credentialsHelp')} />
      <Form form={form} layout="vertical">
        {(connector?.credentialFields ?? []).map((f) => (
          <Form.Item
            key={f.name}
            name={f.name}
            label={fieldLabel(f, i18n.language)}
            extra={connection.credentialFields.includes(f.name) ? t('hub.fieldSet') : f.required ? t('hub.fieldRequired') : undefined}
          >
            <Input.Password autoComplete="new-password" maxLength={2000} />
          </Form.Item>
        ))}
      </Form>
    </FormDrawer>
  );
}

function RunModal({ connection, connector, onClose }: { connection: ConnectionView; connector?: Connector; onClose: () => void }) {
  const { t } = useTranslation(INTEGRATION_NS);
  const [operation, setOperation] = useState<string | undefined>(connector?.operations[0]);
  const [input, setInput] = useState('{}');
  const run = useRunConnection();
  const fb = useFeedback();
  const parsed = parseInput(input);
  return (
    <Modal
      open
      title={t('hub.runTitle', { name: connection.name })}
      onCancel={onClose}
      okText={t('hub.run')}
      okButtonProps={{ disabled: !operation || parsed === null, loading: run.isPending }}
      onOk={async () => {
        try {
          const r = await run.mutateAsync({ id: connection.id, operation: operation as string, input: parsed ?? {} });
          reportRun(r, t, fb, t('hub.runOk', { ref: r.externalRef ?? '' }));
          onClose();
        } catch (e) {
          fb.failed(e);
        }
      }}
    >
      <Form layout="vertical">
        <Form.Item label={t('hub.operation')}>
          <Select aria-label={t('hub.operation')} value={operation} onChange={setOperation} options={(connector?.operations ?? []).map((o) => ({ value: o, label: o }))} />
        </Form.Item>
        <Form.Item label={t('hub.input')} validateStatus={parsed === null ? 'error' : undefined} help={parsed === null ? t('hub.inputInvalid') : t('hub.inputHelp')}>
          <Input.TextArea aria-label={t('hub.input')} rows={6} value={input} onChange={(e) => setInput(e.target.value)} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** D-dev4-15: the Tenant Admin records the cross-border transfer assessment of a connector hosted abroad. */
function AssessmentModal({ connection, onClose }: { connection: ConnectionView; onClose: () => void }) {
  const { t } = useTranslation(INTEGRATION_NS);
  const [reference, setReference] = useState('');
  const assess = useAssessTransfer();
  const fb = useFeedback();
  return (
    <Modal
      open
      title={t('hub.assessmentTitle', { name: connection.name })}
      onCancel={onClose}
      okText={t('hub.recordAssessment')}
      okButtonProps={{ disabled: !reference.trim(), loading: assess.isPending }}
      onOk={async () => {
        try {
          await assess.mutateAsync({ id: connection.id, reference: reference.trim() });
          fb.saved();
          onClose();
        } catch (e) {
          fb.failed(e);
        }
      }}
    >
      <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t('hub.assessmentHelp')} />
      <Form layout="vertical">
        <Form.Item label={t('hub.assessmentReference')} required>
          <Input aria-label={t('hub.assessmentReference')} maxLength={200} value={reference} onChange={(e) => setReference(e.target.value)} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function Runs() {
  const { t } = useTranslation(INTEGRATION_NS);
  const [connection, setConnection] = useState<UUID | undefined>();
  const connections = useConnections();
  const q = useRuns(connection);
  const retry = useRetryRun();
  const canEdit = usePermission(P.INTEGRATION_UPDATE);
  const fb = useFeedback();
  const [detail, setDetail] = useState<RunView | null>(null);
  return (
    <>
      <Select
        allowClear
        aria-label={t('hub.connection')}
        placeholder={t('hub.connection')}
        style={{ width: 280, marginBottom: 12 }}
        value={connection}
        onChange={setConnection}
        options={(connections.data ?? []).map((c) => ({ value: c.id, label: c.name }))}
      />
      <DataTable<RunView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.attemptedAt'), render: (_, r) => formatDateTime(r.startedAt) },
          { title: t('hub.connection'), render: (_, r) => connections.data?.find((c) => c.id === r.connectionId)?.name ?? r.connectionId },
          { title: t('hub.operation'), dataIndex: 'operation' },
          { title: t('hub.trigger'), render: (_, r) => t(`trigger.${r.trigger}`, { defaultValue: r.trigger }) },
          { title: t('field.status'), render: (_, r) => <Tag color={r.status === 'SUCCEEDED' ? 'green' : r.status === 'FAILED' ? 'red' : 'blue'}>{t(`runStatus.${r.status}`)}</Tag> },
          { title: t('field.attempts'), dataIndex: 'attempt', align: 'right' },
          { title: t('field.error'), render: (_, r) => r.error ?? '' },
          {
            title: '',
            render: (_, r) => (
              <Space>
                <Button size="small" onClick={() => setDetail(r)}>
                  {t('webhooks.log')}
                </Button>
                {canEdit && r.status === 'FAILED' && !r.retried ? (
                  <Button
                    size="small"
                    onClick={async () => {
                      try {
                        reportRun(await retry.mutateAsync(r.id), t, fb, t('hub.runOk', { ref: '' }));
                      } catch (e) {
                        fb.failed(e);
                      }
                    }}
                  >
                    {t('hub.retry')}
                  </Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {detail ? (
        <Modal open width={720} footer={null} title={t('webhooks.log')} onCancel={() => setDetail(null)}>
          <Typography.Text type="secondary">{t('hub.maskedHelp')}</Typography.Text>
          <Typography.Title level={5}>{t('hub.request')}</Typography.Title>
          <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{JSON.stringify(detail.request, null, 2)}</pre>
          <Typography.Title level={5}>{t('hub.response')}</Typography.Title>
          <pre style={{ whiteSpace: 'pre-wrap', fontSize: 12 }}>{JSON.stringify(detail.response, null, 2)}</pre>
        </Modal>
      ) : null}
    </>
  );
}
