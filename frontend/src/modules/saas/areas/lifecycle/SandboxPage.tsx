import { useState } from 'react';
import { Alert, Button, Drawer, Form, Input, Space, Switch, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, DescriptionList, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import { sandboxReport, type Sandbox } from './api';
import { useRequestSandbox, useSandboxes } from './queries';
import { LIFECYCLE_NS } from './i18n';

const STATUS_COLOURS: Record<string, string> = { REQUESTED: 'default', PROVISIONING: 'blue', READY: 'green', FAILED: 'red', EXPIRED: 'default' };
const OPEN = ['REQUESTED', 'PROVISIONING', 'READY'];

const rowsOf = (s: Sandbox) => Object.values(sandboxReport<number>(s.copied)).reduce((a, b) => a + b, 0);

/**
 * Tenant sandboxes (BR-SAAS-031): the Tenant Admin requests a copy of the tenant's data (personal data masked by
 * default) to try configuration, imports and training; the page follows its preparation and shows what was copied,
 * what was not and when it ends. One open sandbox per tenant.
 */
export function SandboxPage() {
  const { t } = useTranslation(LIFECYCLE_NS);
  const q = useSandboxes();
  const [requesting, setRequesting] = useState(false);
  const [open, setOpen] = useState<Sandbox | null>(null);
  const hasOpen = (q.data ?? []).some((s) => OPEN.includes(s.status));
  return (
    <div>
      <PageHeader
        title={t('sandbox.title')}
        subTitle={t('sandbox.subTitle')}
        extra={
          <Button type="primary" disabled={hasOpen} onClick={() => setRequesting(true)}>
            {t('sandbox.new')}
          </Button>
        }
      />
      {hasOpen ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('sandbox.openExists')} /> : null}
      <DataTable<Sandbox>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('sandbox.requestedAt'), dataIndex: 'requestedAt', render: (v: string) => formatDateTime(v) },
          { title: t('sandbox.status'), dataIndex: 'status', render: (s: string) => <Tag color={STATUS_COLOURS[s] ?? 'default'}>{t(`sandboxStatus.${s}`, { defaultValue: s })}</Tag> },
          { title: t('sandbox.masked'), dataIndex: 'maskPii', render: (m: boolean) => (m ? t('sandbox.yes') : <Tag color="orange">{t('sandbox.no')}</Tag>) },
          { title: t('sandbox.reason'), dataIndex: 'reason', render: (v?: string | null) => v ?? '—' },
          { title: t('sandbox.tables'), key: 'tables', render: (_, s) => formatNumber(Object.keys(sandboxReport(s.copied)).length) },
          { title: t('sandbox.rows'), key: 'rows', render: (_, s) => formatNumber(rowsOf(s)) },
          { title: t('sandbox.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => (v ? formatDateTime(v) : '—') },
          {
            key: 'actions',
            render: (_, s) => (
              <Button size="small" onClick={() => setOpen(s)}>
                {t('sandbox.details')}
              </Button>
            ),
          },
        ]}
      />
      {requesting ? <RequestDrawer onClose={() => setRequesting(false)} /> : null}
      <DetailDrawer sandbox={open} onClose={() => setOpen(null)} />
    </div>
  );
}

function RequestDrawer({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(LIFECYCLE_NS);
  const feedback = useFeedback();
  const request = useRequestSandbox();
  const [form] = Form.useForm<{ maskPii: boolean; reason: string }>();
  const mask = Form.useWatch('maskPii', form) ?? true;
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return; // the form shows what is missing
    try {
      await request.mutateAsync({ maskPii: v.maskPii, reason: v.reason.trim() });
      feedback.done(t('sandbox.requested'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={t('sandbox.requestTitle')} onSubmit={() => void submit()} submitting={request.isPending} error={request.error} submitLabel={t('sandbox.new')}>
      <Typography.Paragraph type="secondary">{t('sandbox.requestHint')}</Typography.Paragraph>
      <Form form={form} layout="vertical" initialValues={{ maskPii: true }}>
        <Form.Item name="maskPii" label={t('sandbox.maskPii')} valuePropName="checked">
          <Switch aria-label={t('sandbox.maskPii')} />
        </Form.Item>
        {!mask ? <Alert type="warning" showIcon style={{ marginBottom: 16 }} message={t('sandbox.maskPiiOffWarning')} description={t('sandbox.maskPiiOffWho')} /> : null}
        <Form.Item name="reason" label={t('sandbox.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function DetailDrawer({ sandbox, onClose }: { sandbox: Sandbox | null; onClose: () => void }) {
  const { t } = useTranslation(LIFECYCLE_NS);
  const copied = Object.entries(sandboxReport<number>(sandbox?.copied)).map(([table, rows]) => ({ table, rows }));
  const skipped = Object.entries(sandboxReport<string>(sandbox?.skipped)).map(([table, why]) => ({ table, why }));
  const unmasked = Object.entries(sandboxReport<string>(sandbox?.unmasked)).map(([column, why]) => ({ column, why }));
  return (
    <Drawer open={!!sandbox} width={760} onClose={onClose} destroyOnHidden title={sandbox ? t('sandbox.detailTitle', { slug: sandbox.sandboxSlug ?? '' }) : ''}>
      {sandbox ? (
        <Space direction="vertical" size={16} style={{ width: '100%' }}>
          <DescriptionList
            column={2}
            items={[
              { label: t('sandbox.status'), value: t(`sandboxStatus.${sandbox.status}`, { defaultValue: sandbox.status }) },
              { label: t('sandbox.masked'), value: sandbox.maskPii ? t('sandbox.yes') : t('sandbox.no') },
              { label: t('sandbox.requestedAt'), value: formatDateTime(sandbox.requestedAt) },
              { label: t('sandbox.expiresAt'), value: sandbox.expiresAt ? formatDateTime(sandbox.expiresAt) : '—' },
              { label: t('sandbox.rows'), value: formatNumber(rowsOf(sandbox)) },
              { label: t('sandbox.reason'), value: sandbox.reason ?? '—' },
            ]}
          />
          {sandbox.error ? <Alert type="error" showIcon message={t('sandbox.error')} description={sandbox.error} /> : null}
          {sandbox.status === 'READY' ? <Alert type="info" showIcon message={t('sandbox.signInNote')} /> : null}
          <Typography.Title level={5}>{t('sandbox.tables')}</Typography.Title>
          <DataTable<{ table: string; rows: number }>
            data={copied}
            rowKey="table"
            columns={[
              { title: t('sandbox.table'), dataIndex: 'table' },
              { title: t('sandbox.rows'), dataIndex: 'rows', render: (n: number) => formatNumber(n) },
            ]}
          />
          {sandbox.maskPii && sandbox.status === 'READY' ? (
            <>
              <Typography.Title level={5}>{t('sandbox.unmasked')}</Typography.Title>
              <Typography.Paragraph type="secondary">{t('sandbox.unmaskedNote')}</Typography.Paragraph>
              <DataTable<{ column: string; why: string }>
                data={unmasked}
                rowKey="column"
                columns={[
                  { title: t('sandbox.column'), dataIndex: 'column' },
                  { title: t('sandbox.why'), dataIndex: 'why' },
                ]}
              />
            </>
          ) : null}
          <Typography.Title level={5}>{t('sandbox.skipped')}</Typography.Title>
          <Typography.Paragraph type="secondary">{t('sandbox.skippedNote')}</Typography.Paragraph>
          <DataTable<{ table: string; why: string }>
            data={skipped}
            rowKey="table"
            columns={[
              { title: t('sandbox.table'), dataIndex: 'table' },
              { title: t('sandbox.why'), dataIndex: 'why' },
            ]}
          />
        </Space>
      ) : null}
    </Drawer>
  );
}
