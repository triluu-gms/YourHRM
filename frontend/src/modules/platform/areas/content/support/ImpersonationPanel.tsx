import { Alert, Button, Card, Form, Input, Space, Switch, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { CONTENT_NS } from '../i18n';
import { isOpenGrant, type GrantView, type ImpersonationStart, type ImpersonationView } from './api';
import { useImpersonationCommand, useImpersonations } from './queries';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/**
 * "View as user" inside an approved grant (BR-SAAS-035): only when the tenant approved it in the grant; read only by
 * default (read-write only for a READ_WRITE grant); approvals, password/MFA, pay release and signing stay blocked.
 */
export function ImpersonationPanel({ grant }: { grant: GrantView }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const usable = isOpenGrant(grant) && grant.status !== 'REQUESTED';
  const q = useImpersonations(grant.tenantId, grant.id, !!grant.allowsImpersonation);
  const cmd = useImpersonationCommand(grant.tenantId, grant.id);
  const [form] = Form.useForm<ImpersonationStart>();
  if (!grant.allowsImpersonation) {
    return <Typography.Paragraph type="secondary">{t('imp.notConsented')}</Typography.Paragraph>;
  }
  const open = q.data?.find((s) => !s.endedAt);
  const start = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await cmd.mutateAsync({ userAccountId: v.userAccountId.trim(), reason: v.reason, readWrite: !!v.readWrite });
      feedback.done(t('imp.started'));
      form.resetFields();
    } catch {
      // shown below
    }
  };
  return (
    <Card size="small" title={t('imp.title')} style={{ marginTop: 16 }}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('imp.hint')} />
      {cmd.error ? <ProblemAlert error={cmd.error} style={{ marginBottom: 12 }} /> : null}
      {open ? (
        <Space style={{ marginBottom: 12 }}>
          <Typography.Text strong>{t('imp.viewingAs', { user: open.userName ?? open.impersonatedUserId })}</Typography.Text>
          <Button
            danger
            size="small"
            loading={cmd.isPending}
            onClick={async () => {
              try {
                await cmd.mutateAsync(null);
                feedback.done();
              } catch {
                // shown above
              }
            }}
          >
            {t('imp.end')}
          </Button>
        </Space>
      ) : null}
      {usable ? (
        <Form form={form} layout="vertical" initialValues={{ readWrite: false }}>
          <Form.Item name="userAccountId" label={t('imp.userId')} rules={[{ required: true, pattern: UUID_RE, message: t('bg.uuidRule') }]}>
            <Input />
          </Form.Item>
          <Form.Item name="reason" label={t('support.reason')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="readWrite" label={t('imp.readWrite')} valuePropName="checked" extra={grant.accessMode === 'READ' ? t('imp.readOnlyGrant') : null}>
            <Switch disabled={grant.accessMode === 'READ'} />
          </Form.Item>
          <Button type="primary" loading={cmd.isPending} onClick={() => void start()}>
            {t('imp.start')}
          </Button>
        </Form>
      ) : null}
      <DataTable<ImpersonationView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('imp.user'), dataIndex: 'impersonatedUserId', render: (id: string, s) => s.userName ?? id },
          { title: t('imp.mode'), dataIndex: 'readWrite', render: (rw: boolean) => t(rw ? 'support.mode.READ_WRITE' : 'support.mode.READ') },
          { title: t('imp.startedAt'), dataIndex: 'startedAt', render: (d: string) => formatDateTime(d) },
          { title: t('support.endedAt'), dataIndex: 'endedAt', render: (d?: string | null) => (d ? formatDateTime(d) : '—') },
          { title: t('support.endReason'), dataIndex: 'endReason', render: (r?: string | null) => (r ? t(`imp.endReason.${r}`, { defaultValue: r }) : '—') },
        ]}
      />
    </Card>
  );
}
