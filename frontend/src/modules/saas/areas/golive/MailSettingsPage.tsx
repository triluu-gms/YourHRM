import { Alert, Button, Card, Form, Input, Typography } from 'antd';
import { SaveOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { useSaveSender, useSender } from './queries';
import { SaasPermissions as P } from '../../permissions';
import { GOLIVE_NS } from './i18n';

interface SenderForm {
  displayName: string;
  replyTo?: string;
}

/** US-SAAS-058: the sender name and Reply-To of the tenant's system e-mails (the From address is the platform's). */
export function MailSettingsPage() {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useSender();
  const save = useSaveSender();
  const canEdit = usePermission(P.MAIL_SETTINGS_UPDATE);
  const fb = useFeedback();
  const [form] = Form.useForm<SenderForm>();
  const s = q.data;
  const submit = async () => {
    let v: SenderForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ displayName: v.displayName.trim(), replyTo: v.replyTo?.trim() || null });
      fb.saved();
    } catch {
      // shown above the form
    }
  };
  const name = Form.useWatch('displayName', form);
  return (
    <div>
      <PageHeader title={t('mail.title')} subTitle={t('mail.subTitle')} />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {!s ? (
        <DataTable data={[]} isLoading={q.isLoading} />
      ) : (
        <Card style={{ maxWidth: 640 }}>
          {!s.configured ? <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('mail.notConfigured')} /> : null}
          {save.error ? <ProblemAlert error={save.error} style={{ marginBottom: 16 }} /> : null}
          <Form<SenderForm> form={form} layout="vertical" disabled={!canEdit} initialValues={{ displayName: s.displayName ?? '', replyTo: s.replyTo ?? '' }}>
            <Form.Item
              name="displayName"
              label={t('mail.displayName')}
              rules={[
                { required: true, whitespace: true, message: t('mail.nameRequired') },
                { max: 100, message: t('mail.nameInvalid') },
                { pattern: /^[^<>"@\r\n]*$/, message: t('mail.nameInvalid') },
              ]}
            >
              <Input maxLength={100} />
            </Form.Item>
            <Form.Item name="replyTo" label={t('mail.replyTo')} rules={[{ type: 'email', message: t('mail.replyToInvalid') }]}>
              <Input maxLength={254} />
            </Form.Item>
          </Form>
          <Typography.Paragraph type="secondary">
            {t('mail.preview')}: <code>{`${name || s.displayName || ''} <${s.from}>`}</code>
          </Typography.Paragraph>
          <PermissionGate anyOf={P.MAIL_SETTINGS_UPDATE}>
            <Button type="primary" icon={<SaveOutlined />} loading={save.isPending} onClick={() => void submit()}>
              {t('mail.save')}
            </Button>
          </PermissionGate>
        </Card>
      )}
    </div>
  );
}
