import { useEffect, useState } from 'react';
import { Button, Divider, Form, Input, InputNumber, Select, Space, Switch, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { applyFieldErrors } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { TEMPLATE_TYPES, type Competency, type RatingBand, type TemplateView } from './api';
import { useSaveTemplate, useTemplates } from './queries';
import { APPRAISAL_NS } from './i18n';

/**
 * Appraisal templates (BR-PPL-090/094): goal / competency weights, the score scale, competencies and the rating
 * scale with its distribution guide. A template used by appraisals keeps its scoring rules (backend `template-in-use`).
 */
export function AppraisalTemplatesPage() {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const canUpdate = usePermission(P.APPRAISAL_UPDATE);
  const query = useTemplates();
  const [editing, setEditing] = useState<TemplateView | 'new' | null>(null);

  return (
    <div>
      <PageHeader
        title={ta('templates.title')}
        subTitle={ta('templates.intro')}
        extra={
          canUpdate ? (
            <Button type="primary" onClick={() => setEditing('new')}>
              {ta('templates.new')}
            </Button>
          ) : null
        }
      />
      <DataTable<TemplateView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: ta('templates.empty') }}
        columns={[
          { title: ta('templates.code'), dataIndex: 'code' },
          { title: ta('templates.name'), dataIndex: 'name' },
          { title: ta('templates.type'), dataIndex: 'templateType', render: (v: string) => ta(`templateTypes.${v}`, { defaultValue: v }) },
          {
            title: ta('templates.weights'),
            key: 'weights',
            render: (_, x) => `${x.goalWeight ?? 0}% / ${x.competencyWeight ?? 0}%`,
          },
          { title: ta('templates.scoreMax'), dataIndex: 'scoreMax', align: 'right' },
          {
            title: ta('templates.ratingScale'),
            key: 'scale',
            render: (_, x) => (x.ratingScale ?? []).map((b) => <Tag key={b.code}>{b.code}</Tag>),
          },
          {
            title: t('field.status'),
            dataIndex: 'active',
            render: (v: boolean) => (v ? <Tag color="green">{ta('common.active')}</Tag> : <Tag>{ta('common.inactive')}</Tag>),
          },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, x) =>
              canUpdate ? (
                <Button type="link" size="small" onClick={() => setEditing(x)}>
                  {t('action.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
      <TemplateDrawer value={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

interface TemplateForm {
  code: string;
  name: string;
  templateType: string;
  goalWeight: number;
  competencyWeight: number;
  scoreMax: number;
  competencies: Competency[];
  ratingScale: RatingBand[];
  active: boolean;
}

const DEFAULT_SCALE: RatingBand[] = [
  { code: 'A', name: 'Xuất sắc', minScore: 4.5 },
  { code: 'B', name: 'Tốt', minScore: 3.5 },
  { code: 'C', name: 'Đạt', minScore: 2.5 },
  { code: 'D', name: 'Chưa đạt', minScore: 0 },
];

function TemplateDrawer({ value, onClose }: { value: TemplateView | 'new' | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<TemplateForm>();
  const save = useSaveTemplate();
  const editing = value && value !== 'new' ? value : null;

  useEffect(() => {
    if (!value) return;
    form.resetFields();
    if (editing)
      form.setFieldsValue({
        code: editing.code,
        name: editing.name,
        templateType: editing.templateType,
        goalWeight: editing.goalWeight ?? 0,
        competencyWeight: editing.competencyWeight ?? 0,
        scoreMax: editing.scoreMax ?? 5,
        competencies: editing.competencies ?? [],
        ratingScale: editing.ratingScale ?? [],
        active: editing.active,
      });
    save.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [value, form]);

  const submit = async () => {
    let v: TemplateForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        id: editing?.id,
        body: {
          code: v.code.trim(),
          name: v.name.trim(),
          templateType: v.templateType,
          goalWeight: v.goalWeight,
          competencyWeight: v.competencyWeight,
          scoreMax: v.scoreMax,
          competencies: (v.competencies ?? []).map((c) => ({ code: c.code.trim(), name: c.name.trim(), weight: c.weight ?? null })),
          ratingScale: (v.ratingScale ?? []).map((b) => ({
            code: b.code.trim(),
            name: b.name.trim(),
            minScore: b.minScore,
            guidePct: b.guidePct ?? null,
          })),
          active: v.active,
          version: editing?.version ?? null,
        },
      });
      fb.done(ta('templates.saved'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: ta('cycles.required') }];
  return (
    <FormDrawer
      open={!!value}
      onClose={onClose}
      width={760}
      title={editing ? ta('templates.edit') : ta('templates.new')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={{ templateType: 'MIXED', goalWeight: 70, competencyWeight: 30, scoreMax: 5, active: true, competencies: [], ratingScale: DEFAULT_SCALE }}
      >
        <Space wrap align="start">
          <Form.Item name="code" label={ta('templates.code')} rules={[...required, { max: 50 }]}>
            <Input disabled={!!editing} />
          </Form.Item>
          <Form.Item name="name" label={ta('templates.name')} rules={[...required, { max: 200 }]}>
            <Input style={{ width: 300 }} />
          </Form.Item>
          <Form.Item name="templateType" label={ta('templates.type')} rules={required}>
            <Select style={{ width: 180 }} options={TEMPLATE_TYPES.map((x) => ({ value: x, label: ta(`templateTypes.${x}`) }))} />
          </Form.Item>
        </Space>
        <Space wrap align="start">
          <Form.Item name="goalWeight" label={ta('templates.goalWeight')} rules={required}>
            <InputNumber min={0} max={100} addonAfter="%" />
          </Form.Item>
          <Form.Item name="competencyWeight" label={ta('templates.competencyWeight')} rules={required}>
            <InputNumber min={0} max={100} addonAfter="%" />
          </Form.Item>
          <Form.Item name="scoreMax" label={ta('templates.scoreMax')} rules={required}>
            <InputNumber min={1} />
          </Form.Item>
          <Form.Item name="active" label={ta('common.active')} valuePropName="checked">
            <Switch />
          </Form.Item>
        </Space>
        <Typography.Text type="secondary">{ta('templates.weightsHint')}</Typography.Text>

        <Divider orientation="left">{ta('templates.competencies')}</Divider>
        <Form.List name="competencies">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} align="baseline" wrap>
                  <Form.Item name={[f.name, 'code']} rules={required}>
                    <Input placeholder={ta('templates.code')} aria-label={ta('templates.competencyCode')} style={{ width: 120 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'name']} rules={required}>
                    <Input placeholder={ta('templates.name')} aria-label={ta('templates.competencyName')} style={{ width: 280 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'weight']}>
                    <InputNumber min={0} max={100} addonAfter="%" placeholder={ta('templates.weight')} aria-label={ta('templates.weight')} />
                  </Form.Item>
                  <Button type="link" danger onClick={() => remove(f.name)}>
                    {t('action.delete')}
                  </Button>
                </Space>
              ))}
              <Button onClick={() => add({ code: '', name: '' })}>{ta('templates.addCompetency')}</Button>
            </>
          )}
        </Form.List>

        <Divider orientation="left">{ta('templates.ratingScale')}</Divider>
        <Typography.Paragraph type="secondary">{ta('templates.scaleHint')}</Typography.Paragraph>
        <Form.List name="ratingScale">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} align="baseline" wrap>
                  <Form.Item name={[f.name, 'code']} rules={required}>
                    <Input placeholder={ta('templates.code')} aria-label={ta('templates.ratingCode')} style={{ width: 90 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'name']} rules={required}>
                    <Input placeholder={ta('templates.name')} aria-label={ta('templates.ratingName')} style={{ width: 200 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'minScore']} rules={required}>
                    <InputNumber min={0} placeholder={ta('templates.minScore')} aria-label={ta('templates.minScore')} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'guidePct']}>
                    <InputNumber min={0} max={100} addonAfter="%" placeholder={ta('templates.guidePct')} aria-label={ta('templates.guidePct')} />
                  </Form.Item>
                  <Button type="link" danger onClick={() => remove(f.name)}>
                    {t('action.delete')}
                  </Button>
                </Space>
              ))}
              <Button onClick={() => add({ code: '', name: '' })}>{ta('templates.addBand')}</Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}
