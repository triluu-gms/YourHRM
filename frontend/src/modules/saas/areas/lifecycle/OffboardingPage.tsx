import { useState } from 'react';
import { Alert, Button, Form, Input, Modal, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import type { ExportPassphrase, TenantExport } from './api';
import { useExportLink, useExportPassphrase, useOffboarding, useRequestExport } from './queries';
import { useStepUp } from '../privacy/components';
import { LIFECYCLE_NS } from './i18n';

export const EXPORT_COLOURS: Record<string, string> = {
  REQUESTED: 'gold',
  RUNNING: 'blue',
  READY: 'green',
  FAILED: 'red',
  EXPIRED: 'default',
};

/**
 * Offboarding, tenant side (P8; BR-SAAS-018, NFR-SAAS-019): the tenant status and retention date, the full exports
 * with their status; the Tenant Owner requests a new export, downloads it through a short-lived signed link and reads
 * the passphrase on a separate call (both audited). The passphrase needs a fresh MFA sign-in (403 `step-up-required`
 * sends the owner through Keycloak and back, D-dev2-03).
 */
export function OffboardingPage() {
  const { t } = useTranslation(LIFECYCLE_NS);
  const feedback = useFeedback();
  const q = useOffboarding();
  const link = useExportLink();
  const secret = useExportPassphrase();
  const stepUp = useStepUp();
  const [requesting, setRequesting] = useState(false);
  const [passphrase, setPassphrase] = useState<ExportPassphrase | null>(null);
  const o = q.data;

  const download = async (e: TenantExport) => {
    try {
      const l = await link.mutateAsync(e.id);
      window.open(l.url, '_blank', 'noopener');
      feedback.done(t('offboarding.linkHint'));
    } catch (err) {
      feedback.failed(err);
    }
  };
  const reveal = async (e: TenantExport) => {
    try {
      setPassphrase(await secret.mutateAsync(e.id));
    } catch (err) {
      if (!stepUp(err)) feedback.failed(err);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('offboarding.title')}
        subTitle={t('offboarding.subTitle')}
        extra={
          o?.owner ? (
            <PermissionGate anyOf={P.TENANT_EXPORT}>
              <Button type="primary" onClick={() => setRequesting(true)} disabled={o.state === 'PURGED'}>
                {t('offboarding.request')}
              </Button>
            </PermissionGate>
          ) : null
        }
      />
      {q.error ? <ProblemAlert error={q.error} style={{ marginBottom: 12 }} /> : null}
      {o ? (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
          <DescriptionList
            column={3}
            items={[
              { label: t('offboarding.state'), value: <Tag>{t(`tenantState.${o.state}`, { defaultValue: o.state })}</Tag> },
              { label: t('offboarding.purgeDueAt'), value: formatDate(o.purgeDueAt) },
              { label: t('offboarding.purgedAt'), value: formatDate(o.purgedAt) },
            ]}
          />
          {o.purgeDueAt && !o.purgedAt ? (
            <Alert type="warning" showIcon message={t('offboarding.retentionInfo', { date: formatDate(o.purgeDueAt) })} />
          ) : null}
          {o.state === 'TERMINATING' || o.state === 'TERMINATED' ? (
            <Alert
              type="info"
              showIcon
              data-testid="offboarding-checklist"
              message={t('offboarding.checklistTitle')}
              description={
                <ul style={{ margin: 0, paddingInlineStart: 18 }}>
                  <li>{t('offboarding.checklist.export')}</li>
                  <li>{t('offboarding.checklist.download', { days: 30 })}</li>
                  <li>{t('offboarding.checklist.retentionDuty')}</li>
                  <li>{t('offboarding.checklist.deletion', { date: formatDate(o.purgeDueAt) })}</li>
                </ul>
              }
            />
          ) : null}
          {!o.owner ? <Alert type="info" showIcon message={t('offboarding.notOwner')} /> : null}
          <Typography.Title level={5}>{t('offboarding.exports')}</Typography.Title>
          <DataTable<TenantExport>
            data={o.exports}
            isLoading={q.isLoading}
            columns={[
              { title: t('offboarding.requestedAt'), dataIndex: 'requestedAt', render: (v: string) => formatDateTime(v) },
              { title: t('offboarding.trigger'), dataIndex: 'triggerType', render: (v: string) => t(`trigger.${v}`, { defaultValue: v }) },
              {
                title: t('offboarding.status'),
                dataIndex: 'status',
                render: (s: string, e) => (
                  <Space direction="vertical" size={0}>
                    <Tag color={EXPORT_COLOURS[s] ?? 'default'}>{t(`exportStatus.${s}`, { defaultValue: s })}</Tag>
                    {s === 'FAILED' && e.error ? <Typography.Text type="danger">{e.error}</Typography.Text> : null}
                  </Space>
                ),
              },
              { title: t('offboarding.dueAt'), dataIndex: 'dueAt', render: (v: string) => formatDateTime(v) },
              {
                title: t('offboarding.contents'),
                key: 'contents',
                render: (_, e) =>
                  e.status === 'READY'
                    ? t('offboarding.contentsValue', { tables: formatNumber(e.tableCount), rows: formatNumber(e.rowCount), documents: formatNumber(e.documentCount) })
                    : '—',
              },
              { title: t('offboarding.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => formatDateTime(v) },
              {
                key: 'actions',
                render: (_, e) =>
                  e.status === 'READY' && o.owner ? (
                    <PermissionGate anyOf={P.TENANT_EXPORT}>
                      <Space>
                        <Button size="small" type="primary" loading={link.isPending} onClick={() => void download(e)}>
                          {t('offboarding.download')}
                        </Button>
                        <Button size="small" loading={secret.isPending} onClick={() => void reveal(e)}>
                          {t('offboarding.passphrase')}
                        </Button>
                      </Space>
                    </PermissionGate>
                  ) : null,
              },
            ]}
          />
        </Space>
      ) : null}
      {requesting ? <RequestExportModal onClose={() => setRequesting(false)} /> : null}
      <Modal open={!!passphrase} title={t('offboarding.passphraseTitle')} onCancel={() => setPassphrase(null)} footer={null} destroyOnHidden>
        {passphrase ? (
          <Space direction="vertical" style={{ width: '100%' }}>
            <Typography.Text code copyable data-testid="export-passphrase">
              {passphrase.passphrase}
            </Typography.Text>
            <Typography.Text type="secondary">{t('offboarding.passphraseHint')}</Typography.Text>
            <Typography.Text code copyable>
              {passphrase.decryptCommand}
            </Typography.Text>
          </Space>
        ) : null}
      </Modal>
    </div>
  );
}

function RequestExportModal({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(LIFECYCLE_NS);
  const feedback = useFeedback();
  const request = useRequestExport();
  const [form] = Form.useForm<{ reason?: string }>();
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await request.mutateAsync(v.reason?.trim() || undefined);
      feedback.done(t('offboarding.requested'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('offboarding.requestTitle')} onCancel={onClose} onOk={() => void submit()} okText={t('offboarding.request')} confirmLoading={request.isPending} destroyOnHidden>
      <Typography.Paragraph type="secondary">{t('offboarding.requestHint')}</Typography.Paragraph>
      {request.error ? <ProblemAlert error={request.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="reason" label={t('offboarding.reason')}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
