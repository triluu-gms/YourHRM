import { useState } from 'react';
import { Alert, Button, Form, Input, Select, Switch, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { RecruitmentPermissions as P } from '../../permissions';
import { MESSAGE_PLACEHOLDERS, MESSAGE_PURPOSES, pipelineApi, type MessageTemplate, type MessageTemplateInput } from './api';
import { useMessageTemplates, useRecMutation } from './queries';
import { codeOptions, NS, useCodeLabel } from './components';

/**
 * `/recruitment/message-templates`: bilingual candidate message templates (BR-REC-030). Built-in templates are
 * read-only defaults; saving one under the same code makes a tenant copy.
 */
export function MessageTemplatesPage() {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const templates = useMessageTemplates();
  const [editing, setEditing] = useState<Partial<MessageTemplate> | null>(null);
  const [form] = Form.useForm();
  const save = useRecMutation((v: MessageTemplateInput) => pipelineApi.saveMessageTemplate(v));
  const open = (m: Partial<MessageTemplate>) => {
    form.setFieldsValue({ active: true, purpose: 'GENERAL', ...m });
    setEditing(m);
  };

  return (
    <div>
      <PageHeader
        title={t('templates.title')}
        subTitle={t('templates.subTitle')}
        extra={
          <PermissionGate anyOf={P.PIPELINE_CONFIG_MANAGE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => open({})}>
              {t('templates.new')}
            </Button>
          </PermissionGate>
        }
      />
      <DataTable<MessageTemplate>
        rowKey="code"
        data={templates.data}
        isLoading={templates.isLoading}
        error={templates.error}
        columns={[
          { title: t('field.code'), dataIndex: 'code' },
          { title: t('field.purpose'), dataIndex: 'purpose', render: (v: string) => label('purpose', v) },
          { title: t('field.subjectVi'), dataIndex: 'subjectVi' },
          { title: t('field.subjectEn'), dataIndex: 'subjectEn' },
          {
            title: '',
            key: 'flags',
            render: (_: unknown, m) => (
              <>
                {m.builtIn ? <Tag>{t('config.builtIn')}</Tag> : null}
                {!m.active ? <Tag color="default">{t('templates.inactive')}</Tag> : null}
              </>
            ),
          },
          {
            title: '',
            key: 'edit',
            render: (_: unknown, m) => (
              <PermissionGate anyOf={P.PIPELINE_CONFIG_MANAGE}>
                <Button size="small" onClick={() => open(m)}>
                  {t('action.edit')}
                </Button>
              </PermissionGate>
            ),
          },
        ]}
      />
      <FormDrawer
        open={!!editing}
        width={720}
        onClose={() => setEditing(null)}
        title={t('templates.edit')}
        submitting={save.isPending}
        error={save.error}
        onSubmit={() =>
          void form
            .validateFields()
            .then((v) => save.mutateAsync({ ...v, version: editing?.builtIn ? null : (editing?.version ?? null) }))
            .then(() => {
              feedback.saved();
              setEditing(null);
            })
            .catch(() => undefined)
        }
      >
        <Alert
          type="info"
          showIcon
          style={{ marginBottom: 16 }}
          message={t('templates.placeholders', { list: MESSAGE_PLACEHOLDERS.map((p) => `{{${p}}}`).join(', ') })}
        />
        <Form form={form} layout="vertical">
          <Form.Item name="code" label={t('field.code')} rules={[{ required: true, max: 40 }]}>
            <Input disabled={!!editing?.code} />
          </Form.Item>
          <Form.Item name="purpose" label={t('field.purpose')} rules={[{ required: true }]}>
            <Select options={codeOptions(MESSAGE_PURPOSES, (c) => label('purpose', c))} />
          </Form.Item>
          <Form.Item name="subjectVi" label={t('field.subjectVi')} rules={[{ max: 300 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="bodyVi" label={t('field.bodyVi')} rules={[{ required: true, max: 10000 }]}>
            <Input.TextArea rows={5} />
          </Form.Item>
          <Form.Item name="subjectEn" label={t('field.subjectEn')} rules={[{ max: 300 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="bodyEn" label={t('field.bodyEn')} rules={[{ max: 10000 }]}>
            <Input.TextArea rows={5} />
          </Form.Item>
          <Form.Item name="active" label={t('field.active')} valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      </FormDrawer>
    </div>
  );
}
