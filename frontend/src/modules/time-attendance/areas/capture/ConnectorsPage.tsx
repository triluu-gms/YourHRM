import { useState } from 'react';
import { Button, Form, Modal, Select, Space, Switch, Tag, Tooltip } from 'antd';
import { KeyOutlined, SettingOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { ADAPTERS, CONNECTOR_TYPES, type ConnectorView } from './api';
import { useConfigureConnector, useConnectors } from './queries';
import { useDevices } from '../devices/queries';
import { CAPTURE_NS } from './i18n';
import { AgentCredentialsModal } from './AgentCredentialsModal';

/**
 * Online time clocks (BR-ATT-021, BR-ATT-026, NFR-ATT-004): connector type and protocol, last heartbeat / batch, the
 * agent's offline buffer and the measured clock offset (drift above the legal entity's threshold is flagged).
 */
export function ConnectorsPage() {
  const { t } = useTranslation(CAPTURE_NS);
  const q = useConnectors();
  const canEdit = usePermission(P.DEVICE_UPDATE);
  const [editing, setEditing] = useState<ConnectorView | null>(null);
  const [keys, setKeys] = useState<ConnectorView | null>(null);
  const at = (v?: string | null) => (v ? formatDateTime(v) : '—');

  return (
    <div>
      <PageHeader title={t('connector.title')} subTitle={t('connector.subtitle')} />
      {canEdit ? <ConnectDevice onPick={setEditing} /> : null}
      <DataTable<ConnectorView>
        rowKey="deviceId"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('connector.empty') }}
        columns={[
          { title: t('connector.device'), key: 'device', render: (_, c) => `${c.code} (${c.terminalCode})` },
          { title: t('connector.type'), dataIndex: 'connectorType' },
          { title: t('connector.adapter'), dataIndex: 'adapterCode' },
          { title: t('connector.heartbeat'), key: 'hb', render: (_, c) => at(c.state?.lastHeartbeatAt) },
          { title: t('connector.lastBatch'), key: 'lb', render: (_, c) => at(c.state?.lastBatchAt) },
          {
            title: t('connector.buffer'),
            key: 'buf',
            align: 'right',
            render: (_, c) =>
              c.state?.bufferedCount != null ? (
                <Tooltip title={c.state.oldestBufferedAt ? formatDateTime(c.state.oldestBufferedAt) : undefined}>{c.state.bufferedCount}</Tooltip>
              ) : (
                '—'
              ),
          },
          {
            title: t('connector.clock'),
            key: 'clock',
            render: (_, c) =>
              c.state?.clockOffsetSec != null ? (
                <Tag color={c.clockDrifted ? 'red' : 'green'}>
                  {`${c.clockDrifted ? t('connector.drift') : t('connector.ok')} · ${t('connector.seconds', { n: c.state.clockOffsetSec })}`}
                </Tag>
              ) : (
                '—'
              ),
          },
          { title: t('connector.correction'), dataIndex: 'applyClockCorrection', render: (v: boolean) => (v ? '✓' : '') },
          {
            key: 'actions',
            render: (_: unknown, c: ConnectorView) => (
              <Space>
                {canEdit ? (
                  <Button size="small" icon={<SettingOutlined />} onClick={() => setEditing(c)}>
                    {t('connector.configure')}
                  </Button>
                ) : null}
                {c.connectorType !== 'FILE_IMPORT' ? (
                  <Button size="small" icon={<KeyOutlined />} onClick={() => setKeys(c)}>
                    {t('agentCredential.credentials')}
                  </Button>
                ) : null}
              </Space>
            ),
          },
        ]}
      />
      {editing ? <ConnectorModal connector={editing} onClose={() => setEditing(null)} /> : null}
      {keys ? <AgentCredentialsModal connector={keys} onClose={() => setKeys(null)} /> : null}
    </div>
  );
}

/** Turns a registered file-import clock into an online one: pick it, then configure its connector. */
function ConnectDevice({ onPick }: { onPick: (c: ConnectorView) => void }) {
  const { t } = useTranslation(CAPTURE_NS);
  const devices = useDevices();
  const offline = (devices.data ?? []).filter((d) => d.connectorType === 'FILE_IMPORT' && d.status === 'ACTIVE');
  return (
    <Space style={{ marginBottom: 12 }}>
      <Select
        aria-label={t('connector.connect')}
        placeholder={t('connector.connect')}
        style={{ width: 320 }}
        showSearch
        optionFilterProp="label"
        loading={devices.isLoading}
        value={null}
        options={offline.map((d) => ({ value: d.id, label: `${d.code} – ${d.name}` }))}
        onChange={(id) => {
          const d = offline.find((x) => x.id === id);
          if (d) {
            onPick({
              deviceId: d.id,
              code: d.code,
              terminalCode: d.terminalCode,
              legalEntityId: d.legalEntityId,
              locationId: d.locationId,
              timeZone: d.timeZone,
              connectorType: 'AGENT_PUSH',
              adapterCode: null,
              applyClockCorrection: false,
              status: d.status,
              version: d.version,
              state: null,
              clockDrifted: false,
              recentBatches: [],
            });
          }
        }}
      />
    </Space>
  );
}

function ConnectorModal({ connector, onClose }: { connector: ConnectorView; onClose: () => void }) {
  const { t } = useTranslation(CAPTURE_NS);
  const { t: tc } = useTranslation();
  const [form] = Form.useForm<{ connectorType: string; adapterCode?: string; applyClockCorrection: boolean }>();
  const configure = useConfigureConnector();
  const fb = useFeedback();
  const type = Form.useWatch('connectorType', form);
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await configure.mutateAsync({
        deviceId: connector.deviceId,
        body: {
          version: connector.version,
          connectorType: v.connectorType,
          adapterCode: v.connectorType === 'FILE_IMPORT' ? null : v.adapterCode,
          applyClockCorrection: v.applyClockCorrection,
        },
      });
      fb.done();
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={`${t('connector.configureTitle')} – ${connector.code}`}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={tc('action.save')}
      cancelText={tc('action.cancel')}
      okButtonProps={{ loading: configure.isPending }}
      destroyOnHidden
    >
      {configure.error ? <ProblemAlert error={configure.error} style={{ marginBottom: 12 }} /> : null}
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          connectorType: connector.connectorType,
          adapterCode: connector.adapterCode ?? undefined,
          applyClockCorrection: connector.applyClockCorrection,
        }}
      >
        <Form.Item name="connectorType" label={t('connector.type')} rules={[{ required: true }]}>
          <Select aria-label={t('connector.type')} options={CONNECTOR_TYPES.map((c) => ({ value: c, label: c }))} />
        </Form.Item>
        {type !== 'FILE_IMPORT' ? (
          <Form.Item name="adapterCode" label={t('connector.adapter')} rules={[{ required: true }]}>
            <Select aria-label={t('connector.adapter')} options={ADAPTERS.map((a) => ({ value: a, label: a }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="applyClockCorrection" label={t('connector.correction')} valuePropName="checked">
          <Switch aria-label={t('connector.correction')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
