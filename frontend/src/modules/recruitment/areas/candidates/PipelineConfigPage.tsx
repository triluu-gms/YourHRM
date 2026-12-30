import { useState } from 'react';
import { Button, Card, Form, Input, InputNumber, Space, Switch, Table, Tabs, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { RecruitmentPermissions as P } from '../../permissions';
import { pipelineApi, type PipelineTemplate, type ReasonCode, type ReasonKind, type StageInput, type StageView } from './api';
import { usePipelineTemplates, useReasonCodes, useRecMutation } from './queries';
import { NS, StageTag, useCodeLabel } from './components';

/** The stages of a new template start from the required ones (BR-REC-027); more are added afterwards. */
const STARTER_STAGES: StageInput[] = [
  { code: 'NEW', nameVi: 'Mới', nameEn: 'New', stageType: 'NEW' },
  { code: 'SCREENING', nameVi: 'Sàng lọc', nameEn: 'Screening', stageType: 'SCREENING' },
  { code: 'INTERVIEW', nameVi: 'Phỏng vấn', nameEn: 'Interview', stageType: 'INTERVIEW' },
  { code: 'OFFER', nameVi: 'Đề nghị', nameEn: 'Offer', stageType: 'OFFER' },
  { code: 'HIRED', nameVi: 'Đã tuyển', nameEn: 'Hired', stageType: 'HIRED' },
  { code: 'REJECTED', nameVi: 'Bị loại', nameEn: 'Rejected', stageType: 'REJECTED' },
  { code: 'WITHDRAWN', nameVi: 'Rút hồ sơ', nameEn: 'Withdrawn', stageType: 'WITHDRAWN' },
];

function TemplatesTab() {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const feedback = useFeedback();
  const canManage = usePermission(P.PIPELINE_CONFIG_MANAGE);
  const templates = usePipelineTemplates();
  const [creating, setCreating] = useState(false);
  const [form] = Form.useForm();
  const create = useRecMutation((v: { code: string; name: string }) =>
    pipelineApi.createTemplate({ ...v, isDefault: false, stages: STARTER_STAGES }),
  );
  const toggle = useRecMutation((s: StageView) => pipelineApi.updateStage(s.id, { active: !s.active, version: s.version }));

  return (
    <>
      <PermissionGate anyOf={P.PIPELINE_CONFIG_MANAGE}>
        <Button icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => setCreating(true)}>
          {t('config.newTemplate')}
        </Button>
      </PermissionGate>
      {templates.error ? <ProblemAlert error={templates.error} /> : null}
      {(templates.data ?? []).map((tpl: PipelineTemplate) => (
        <Card
          key={tpl.id}
          size="small"
          style={{ marginBottom: 12 }}
          title={
            <Space>
              {tpl.name}
              <Tag>{tpl.code}</Tag>
              {tpl.isDefault ? <Tag color="blue">{t('config.default')}</Tag> : null}
            </Space>
          }
        >
          <Table<StageView>
            size="small"
            rowKey="id"
            pagination={false}
            dataSource={tpl.stages}
            columns={[
              { title: '#', dataIndex: 'seq', width: 60 },
              { title: t('field.code'), dataIndex: 'code' },
              { title: t('field.stage'), key: 'name', render: (_: unknown, s) => <StageTag stage={s} /> },
              { title: t('field.stageType'), dataIndex: 'stageType', render: (v: string) => label('stageType', v) },
              {
                title: t('field.active'),
                dataIndex: 'active',
                render: (v: boolean, s) => (
                  <Switch
                    size="small"
                    checked={v}
                    disabled={!canManage}
                    aria-label={`${s.code} ${t('field.active')}`}
                    onChange={() => toggle.mutate(s, { onError: feedback.failed })}
                  />
                ),
              },
            ]}
          />
        </Card>
      ))}
      <FormDrawer
        open={creating}
        onClose={() => setCreating(false)}
        title={t('config.newTemplate')}
        submitting={create.isPending}
        error={create.error}
        onSubmit={() =>
          void form
            .validateFields()
            .then((v) => create.mutateAsync(v))
            .then(() => {
              feedback.created();
              setCreating(false);
            })
            .catch(() => undefined)
        }
      >
        <Form form={form} layout="vertical">
          <Form.Item name="code" label={t('field.code')} rules={[{ required: true, max: 40 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="name" label={t('field.name')} rules={[{ required: true, max: 200 }]}>
            <Input />
          </Form.Item>
        </Form>
      </FormDrawer>
    </>
  );
}

function ReasonsTab({ kind }: { kind: ReasonKind }) {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const reasons = useReasonCodes(kind);
  const [editing, setEditing] = useState<Partial<ReasonCode> | null>(null);
  const [form] = Form.useForm();
  const save = useRecMutation((v: ReasonCode) => pipelineApi.saveReason(v));
  const open = (r: Partial<ReasonCode>) => {
    form.setFieldsValue({ active: true, sortOrder: 0, ...r });
    setEditing(r);
  };
  return (
    <>
      <PermissionGate anyOf={P.PIPELINE_CONFIG_MANAGE}>
        <Button icon={<PlusOutlined />} style={{ marginBottom: 12 }} onClick={() => open({})}>
          {t('config.newReason')}
        </Button>
      </PermissionGate>
      <DataTable<ReasonCode>
        rowKey="code"
        data={reasons.data}
        isLoading={reasons.isLoading}
        error={reasons.error}
        columns={[
          { title: t('field.code'), dataIndex: 'code' },
          { title: t('field.nameVi'), dataIndex: 'nameVi' },
          { title: t('field.nameEn'), dataIndex: 'nameEn' },
          { title: t('field.active'), dataIndex: 'active', render: (v: boolean) => (v ? <Tag color="green">✓</Tag> : <Tag>—</Tag>) },
          { title: '', dataIndex: 'builtIn', render: (v: boolean) => (v ? <Tag>{t('config.builtIn')}</Tag> : null) },
          {
            title: '',
            key: 'edit',
            render: (_: unknown, r) => (
              <PermissionGate anyOf={P.PIPELINE_CONFIG_MANAGE}>
                <Button size="small" onClick={() => open(r)}>
                  {t('action.edit')}
                </Button>
              </PermissionGate>
            ),
          },
        ]}
      />
      <FormDrawer
        open={!!editing}
        onClose={() => setEditing(null)}
        title={t('config.reason')}
        submitting={save.isPending}
        error={save.error}
        onSubmit={() =>
          void form
            .validateFields()
            .then((v) => save.mutateAsync({ ...v, kind, version: editing?.builtIn ? null : editing?.version }))
            .then(() => {
              feedback.saved();
              setEditing(null);
            })
            .catch(() => undefined)
        }
      >
        <Form form={form} layout="vertical">
          <Form.Item name="code" label={t('field.code')} rules={[{ required: true, max: 40 }]}>
            <Input disabled={!!editing?.code} />
          </Form.Item>
          <Form.Item name="nameVi" label={t('field.nameVi')} rules={[{ required: true, max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="nameEn" label={t('field.nameEn')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
          <Form.Item name="sortOrder" label={t('field.sortOrder')}>
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item name="active" label={t('field.active')} valuePropName="checked">
            <Switch />
          </Form.Item>
        </Form>
      </FormDrawer>
    </>
  );
}

/** `/recruitment/pipeline-config`: pipeline templates and the rejection / withdrawal reasons (BR-REC-027/029). */
export function PipelineConfigPage() {
  const { t } = useTranslation(NS);
  return (
    <div>
      <PageHeader title={t('config.title')} subTitle={t('config.subTitle')} />
      <Tabs
        items={[
          { key: 'templates', label: t('config.templates'), children: <TemplatesTab /> },
          { key: 'rejection', label: t('config.rejectionReasons'), children: <ReasonsTab kind="REJECTION" /> },
          { key: 'withdrawal', label: t('config.withdrawalReasons'), children: <ReasonsTab kind="WITHDRAWAL" /> },
        ]}
      />
    </div>
  );
}
