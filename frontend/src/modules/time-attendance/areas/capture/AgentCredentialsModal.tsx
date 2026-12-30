import { useState } from 'react';
import { Alert, Button, DatePicker, Form, Input, Modal, Space, Tag, Tooltip, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { AGENT_API_PATH, type AgentCredentialView, type ConnectorView } from './api';
import { useAgentCredentials, useIssueAgentCredential, useRevokeAgentCredential } from './queries';
import { CAPTURE_NS } from './i18n';

/**
 * Device credentials of the on-prem agent / push API (P2C BR-ATT-021, NFR-ATT-004 / 010). A new credential is shown
 * once, here, and never again (the backend keeps only its hash); revoking needs a reason and is audited.
 * ATT-P2C-05: the expiry defaults to 12 months and is at most 24 months away (the backend refuses more); old
 * credentials without expiry and the ones expiring within 30 days are labelled so that they get rotated.
 */
/** ATT-P2C-05: the form's default expiry, 12 months from today. */
export const defaultExpiry = (): Dayjs => dayjs().add(12, 'month');
/** Last day that may be picked: the backend allows at most 730 days from the issue, the picked day ends at 23:59. */
const lastPickable = (): Dayjs => dayjs().add(729, 'day').endOf('day');
const notPickable = (d: Dayjs) => d.isBefore(dayjs().add(1, 'day').startOf('day')) || d.isAfter(lastPickable());

export function AgentCredentialsModal({ connector, onClose }: { connector: ConnectorView; onClose: () => void }) {
  const { t } = useTranslation(CAPTURE_NS);
  const { t: tc } = useTranslation();
  const fb = useFeedback();
  const canEdit = usePermission(P.DEVICE_UPDATE);
  const list = useAgentCredentials(connector.deviceId);
  const issue = useIssueAgentCredential(connector.deviceId);
  const revoke = useRevokeAgentCredential(connector.deviceId);
  const [label, setLabel] = useState('');
  const [expires, setExpires] = useState<Dayjs | null>(defaultExpiry);
  const [token, setToken] = useState<string | null>(null);
  const [revoking, setRevoking] = useState<AgentCredentialView | null>(null);
  const [reason, setReason] = useState('');

  const doIssue = async () => {
    try {
      const r = await issue.mutateAsync({ label: label.trim(), expiresAt: expires ? expires.endOf('day').toISOString() : null });
      setToken(r.token);
      setLabel('');
      setExpires(defaultExpiry());
    } catch {
      // shown in the modal
    }
  };
  const doRevoke = async () => {
    if (!revoking) return;
    try {
      await revoke.mutateAsync({ id: revoking.id, reason: reason.trim() });
      fb.done(t('agentCredential.revokedOk'));
      setRevoking(null);
      setReason('');
    } catch {
      // shown in the modal
    }
  };
  const state = (c: AgentCredentialView) =>
    c.revokedAt ? (
      <Tag>{t('agentCredential.revoked')}</Tag>
    ) : c.active && c.noExpiry ? (
      <Tooltip title={t('agentCredential.noExpiryHint')}>
        <Tag color="red">{t('agentCredential.noExpiry')}</Tag>
      </Tooltip>
    ) : c.active && c.expiringSoon ? (
      <Tag color="gold">{t('agentCredential.expiringSoon')}</Tag>
    ) : c.active ? (
      <Tag color="green">{t('agentCredential.active')}</Tag>
    ) : (
      <Tag color="orange">{t('agentCredential.expired')}</Tag>
    );

  return (
    <Modal open title={t('agentCredential.title', { code: connector.code })} onCancel={onClose} footer={null} width={860} destroyOnHidden>
      <Typography.Paragraph type="secondary">{t('agentCredential.intro', { path: AGENT_API_PATH })}</Typography.Paragraph>
      {issue.error ? <ProblemAlert error={issue.error} style={{ marginBottom: 12 }} /> : null}
      {token ? (
        <Alert
          type="success"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('agentCredential.issued')}
          description={
            <Typography.Text code copyable aria-label={t('agentCredential.token')}>
              {token}
            </Typography.Text>
          }
          closable
          onClose={() => setToken(null)}
        />
      ) : null}
      {canEdit ? (
        <Space wrap style={{ marginBottom: 12 }}>
          <Input
            aria-label={t('agentCredential.label')}
            placeholder={t('agentCredential.label')}
            maxLength={100}
            style={{ width: 260 }}
            value={label}
            onChange={(e) => setLabel(e.target.value)}
          />
          <DatePicker
            aria-label={t('agentCredential.expiresAt')}
            placeholder={t('agentCredential.expiresAt')}
            format={DATE_FORMAT}
            value={expires}
            onChange={setExpires}
            disabledDate={notPickable}
          />
          <Button type="primary" disabled={!label.trim()} loading={issue.isPending} onClick={() => void doIssue()}>
            {t('agentCredential.issue')}
          </Button>
        </Space>
      ) : null}
      {canEdit ? (
        <Typography.Paragraph type="secondary" style={{ marginTop: -4 }}>
          {t('agentCredential.expiryHint')}
        </Typography.Paragraph>
      ) : null}
      <DataTable<AgentCredentialView>
        rowKey="id"
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('agentCredential.empty') }}
        columns={[
          { title: t('agentCredential.label'), dataIndex: 'label' },
          { title: t('agentCredential.hint'), dataIndex: 'secretHint', render: (v: string) => <code>…{v}</code> },
          { title: t('agentCredential.state'), key: 'state', render: (_, c) => state(c) },
          { title: t('agentCredential.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => (v ? formatDateTime(v) : '—') },
          { title: t('agentCredential.lastUsed'), dataIndex: 'lastUsedAt', render: (v?: string | null) => (v ? formatDateTime(v) : '—') },
          ...(canEdit
            ? [
                {
                  key: 'actions',
                  render: (_: unknown, c: AgentCredentialView) =>
                    c.revokedAt ? (c.revokeReason ?? null) : (
                      <Button size="small" danger onClick={() => setRevoking(c)}>
                        {t('agentCredential.revoke')}
                      </Button>
                    ),
                },
              ]
            : []),
        ]}
      />
      {revoking ? (
        <Modal
          open
          title={t('agentCredential.revokeTitle', { label: revoking.label })}
          onCancel={() => setRevoking(null)}
          onOk={() => void doRevoke()}
          okText={t('agentCredential.revoke')}
          cancelText={tc('action.cancel')}
          okButtonProps={{ danger: true, disabled: !reason.trim(), loading: revoke.isPending }}
          destroyOnHidden
        >
          {revoke.error ? <ProblemAlert error={revoke.error} style={{ marginBottom: 12 }} /> : null}
          <Form layout="vertical">
            <Form.Item label={t('agentCredential.revokeReason')} required>
              <Input.TextArea aria-label={t('agentCredential.revokeReason')} maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
            </Form.Item>
          </Form>
        </Modal>
      ) : null}
    </Modal>
  );
}
