import { useState } from 'react';
import { Alert, Button, Drawer, Form, Input, Modal, Space, Table, Tag, Typography } from 'antd';
import { MinusCircleOutlined, PlusOutlined, ReloadOutlined, SendOutlined, StopOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import {
  isEsignOpen,
  MAX_SIGNERS,
  type EsignCertificate,
  type EsignRequest,
  type EsignSigner,
  type EsignSignerInput,
} from './api';
import { useCancelEsign, useEsignRequests, useRefreshEsign, useSendForEsign } from './queries';
import { DOCUMENTS_NS } from './i18n';

const STATUS_COLOURS: Record<string, string> = {
  SENT: 'processing',
  SIGNED: 'green',
  DECLINED: 'red',
  EXPIRED: 'orange',
  CANCELLED: 'default',
  FAILED: 'red',
};

export function EsignStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(DOCUMENTS_NS);
  return <Tag color={STATUS_COLOURS[status] ?? 'default'}>{t(`esign.status.${status}`, { defaultValue: status })}</Tag>;
}

/**
 * E-signature of one document (BR-CORE-103): its requests with signer progress and certificate evidence, plus
 * sending the current version for signature, refreshing a request from the provider and cancelling it. The backend
 * checks access on the document; the caller shows this only where the user may manage the document.
 */
export function EsignDrawer({
  documentId,
  title,
  canManage,
  onClose,
}: {
  documentId: UUID;
  title: string;
  canManage: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const requests = useEsignRequests(documentId);
  const refresh = useRefreshEsign();
  const [sending, setSending] = useState(false);
  const [cancelling, setCancelling] = useState<EsignRequest | null>(null);
  const inProgress = (requests.data ?? []).some(isEsignOpen);

  const onRefresh = async (r: EsignRequest) => {
    try {
      const updated = await refresh.mutateAsync(r.id);
      fb.done(t('esign.refreshed', { status: t(`esign.status.${updated.status}`, { defaultValue: updated.status }) }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <Drawer open width={860} title={t('esign.title', { title })} onClose={onClose} destroyOnHidden>
      {canManage ? (
        <Space style={{ marginBottom: 12 }}>
          <Button type="primary" icon={<SendOutlined />} disabled={inProgress} onClick={() => setSending(true)}>
            {t('esign.send')}
          </Button>
          {inProgress ? <Typography.Text type="secondary">{t('esign.inProgressHint')}</Typography.Text> : null}
        </Space>
      ) : null}
      <DataTable<EsignRequest>
        data={requests.data}
        isLoading={requests.isLoading}
        error={requests.error}
        locale={{ emptyText: t('esign.empty') }}
        expandable={{ expandedRowRender: (r) => <EsignDetail request={r} /> }}
        columns={[
          { title: t('esign.field.requestedAt'), dataIndex: 'requestedAt', render: (at: string) => formatDateTime(at) },
          { title: t('esign.field.status'), dataIndex: 'status', render: (s: string) => <EsignStatusTag status={s} /> },
          {
            title: t('esign.field.signers'),
            dataIndex: 'signers',
            render: (ss: EsignSigner[]) =>
              t('esign.signedOf', { signed: ss.filter((s) => s.status === 'SIGNED').length, total: ss.length }),
          },
          { title: t('esign.field.version'), key: 'version', render: (_, r) =>
              r.signedVersionNo
                ? t('esign.versionSigned', { source: r.sourceVersionNo, signed: r.signedVersionNo })
                : t('esign.versionSource', { source: r.sourceVersionNo }),
          },
          { title: t('esign.field.provider'), dataIndex: 'provider' },
          {
            key: 'actions',
            render: (_, r) =>
              canManage && isEsignOpen(r) ? (
                <Space size={4}>
                  <Button
                    size="small"
                    icon={<ReloadOutlined />}
                    loading={refresh.isPending && refresh.variables === r.id}
                    onClick={() => void onRefresh(r)}
                  >
                    {t('esign.refresh')}
                  </Button>
                  <Button size="small" danger icon={<StopOutlined />} onClick={() => setCancelling(r)}>
                    {t('esign.cancel')}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      {sending ? <SendEsignModal documentId={documentId} onClose={() => setSending(false)} /> : null}
      {cancelling ? <CancelEsignModal request={cancelling} onClose={() => setCancelling(null)} /> : null}
    </Drawer>
  );
}

function EsignDetail({ request }: { request: EsignRequest }) {
  const { t } = useTranslation(DOCUMENTS_NS);
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      {request.failureReason ? <Alert type="error" showIcon message={request.failureReason} /> : null}
      {request.message ? (
        <Typography.Paragraph type="secondary" style={{ margin: 0 }}>
          {t('esign.field.message')}: {request.message}
        </Typography.Paragraph>
      ) : null}
      <Table<EsignSigner>
        size="small"
        rowKey="order"
        pagination={false}
        dataSource={request.signers}
        columns={[
          { title: '#', dataIndex: 'order', width: 50 },
          { title: t('esign.field.name'), dataIndex: 'name' },
          { title: t('esign.field.email'), dataIndex: 'email' },
          { title: t('esign.field.status'), dataIndex: 'status', render: (s: string) => <EsignStatusTag status={s} /> },
          { title: t('esign.field.signedAt'), dataIndex: 'signedAt', render: (at?: string | null) => formatDateTime(at) },
          { title: t('esign.field.declineReason'), dataIndex: 'declineReason' },
        ]}
      />
      {request.evidence && request.evidence.certificates.length > 0 ? (
        <Table<EsignCertificate>
          size="small"
          rowKey="serial"
          pagination={false}
          title={() => t('esign.certificates')}
          dataSource={request.evidence.certificates}
          columns={[
            { title: t('esign.field.subject'), dataIndex: 'subject' },
            { title: t('esign.field.issuer'), dataIndex: 'issuer' },
            { title: t('esign.field.serial'), dataIndex: 'serial', render: (s: string) => <code>{s}</code> },
            { title: t('esign.field.signingTime'), dataIndex: 'signingTime', render: (at?: string | null) => formatDateTime(at) },
          ]}
        />
      ) : null}
      <Typography.Text type="secondary">
        {t('esign.field.lastCheckedAt')}: {formatDateTime(request.lastCheckedAt) || '—'}
      </Typography.Text>
    </Space>
  );
}

interface SendValues {
  signers: EsignSignerInput[];
  message?: string;
}

/** Signers in signing order (1 to 10, name + e-mail) and an optional message to them. */
export function SendEsignModal({ documentId, onClose }: { documentId: UUID; onClose: () => void }) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const send = useSendForEsign();
  const [form] = Form.useForm<SendValues>();

  const submit = async () => {
    // invalid fields are shown on the form itself
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await send.mutateAsync({
        documentId,
        signers: v.signers.map((s) => ({ name: s.name.trim(), email: s.email.trim() })),
        message: v.message?.trim() || null,
      });
      fb.done(t('esign.sent'));
      onClose();
    } catch {
      // shown in the modal by ProblemAlert
    }
  };

  return (
    <Modal
      open
      width={640}
      title={t('esign.sendTitle')}
      okText={t('esign.sendOk')}
      onOk={() => void submit()}
      confirmLoading={send.isPending}
      onCancel={onClose}
      destroyOnHidden
    >
      {send.error ? <ProblemAlert error={send.error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph type="secondary">{t('esign.sendHint')}</Typography.Paragraph>
      <Form<SendValues> form={form} layout="vertical" initialValues={{ signers: [{ name: '', email: '' }] }}>
        <Form.List name="signers">
          {(fields, { add, remove }) => (
            <>
              {fields.map((field, i) => (
                <Space key={field.key} align="baseline" wrap>
                  <Typography.Text>{i + 1}.</Typography.Text>
                  <Form.Item
                    name={[field.name, 'name']}
                    rules={[{ required: true, whitespace: true, message: t('esign.nameRequired') }]}
                  >
                    <Input placeholder={t('esign.field.name')} aria-label={t('esign.signerName', { no: i + 1 })} style={{ width: 220 }} />
                  </Form.Item>
                  <Form.Item
                    name={[field.name, 'email']}
                    rules={[
                      { required: true, message: t('esign.emailRequired') },
                      { type: 'email', message: t('esign.emailInvalid') },
                    ]}
                  >
                    <Input placeholder={t('esign.field.email')} aria-label={t('esign.signerEmail', { no: i + 1 })} style={{ width: 240 }} />
                  </Form.Item>
                  {fields.length > 1 ? (
                    <Button
                      type="text"
                      icon={<MinusCircleOutlined />}
                      aria-label={t('esign.removeSigner', { no: i + 1 })}
                      onClick={() => remove(field.name)}
                    />
                  ) : null}
                </Space>
              ))}
              <Button
                type="dashed"
                icon={<PlusOutlined />}
                disabled={fields.length >= MAX_SIGNERS}
                onClick={() => add({ name: '', email: '' })}
                style={{ marginBottom: 12 }}
              >
                {t('esign.addSigner')}
              </Button>
            </>
          )}
        </Form.List>
        <Form.Item name="message" label={t('esign.field.message')}>
          <Input.TextArea rows={3} maxLength={1000} aria-label={t('esign.field.message')} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function CancelEsignModal({ request, onClose }: { request: EsignRequest; onClose: () => void }) {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const cancel = useCancelEsign();
  const [reason, setReason] = useState('');

  const submit = async () => {
    try {
      await cancel.mutateAsync({ requestId: request.id, reason: reason.trim() || null });
      fb.done(t('esign.cancelled'));
      onClose();
    } catch {
      // shown in the modal by ProblemAlert
    }
  };

  return (
    <Modal
      open
      title={t('esign.cancelTitle')}
      okText={t('esign.cancelOk')}
      okButtonProps={{ danger: true }}
      onOk={() => void submit()}
      confirmLoading={cancel.isPending}
      onCancel={onClose}
      destroyOnHidden
    >
      {cancel.error ? <ProblemAlert error={cancel.error} style={{ marginBottom: 12 }} /> : null}
      <Input.TextArea
        rows={3}
        maxLength={500}
        placeholder={t('esign.cancelReason')}
        aria-label={t('esign.cancelReason')}
        value={reason}
        onChange={(e) => setReason(e.target.value)}
      />
    </Modal>
  );
}
