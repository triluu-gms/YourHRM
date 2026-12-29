import { useEffect, useState } from 'react';
import { Button, Form, Input, InputNumber, Select, Switch, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { applyFieldErrors } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { KPI_DIRECTIONS, type KpiView } from './api';
import { useKpis, useSaveKpi } from './queries';
import { APPRAISAL_NS } from './i18n';

/** KPI library (BR-PPL-091): the reusable KPIs goals are built from; the code is fixed once created. */
export function KpiLibraryPage() {
  const { t } = useTranslation();
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const canUpdate = usePermission(P.APPRAISAL_UPDATE);
  const query = useKpis();
  const [editing, setEditing] = useState<KpiView | 'new' | null>(null);

  return (
    <div>
      <PageHeader
        title={ta('kpis.title')}
        subTitle={ta('kpis.intro')}
        extra={
          canUpdate ? (
            <Button type="primary" onClick={() => setEditing('new')}>
              {ta('kpis.new')}
            </Button>
          ) : null
        }
      />
      <DataTable<KpiView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: ta('kpis.empty') }}
        columns={[
          { title: ta('kpis.code'), dataIndex: 'code' },
          { title: ta('kpis.name'), dataIndex: 'name' },
          { title: ta('kpis.category'), dataIndex: 'category', render: (v: string | null) => v ?? '—' },
          { title: ta('kpis.unit'), dataIndex: 'unit', render: (v: string | null) => v ?? '—' },
          { title: ta('kpis.direction'), dataIndex: 'direction', render: (v: string) => ta(`directions.${v}`, { defaultValue: v }) },
          { title: ta('kpis.defaultWeight'), dataIndex: 'defaultWeight', align: 'right', render: (v: number | null) => v ?? '—' },
          {
            title: t('field.status'),
            dataIndex: 'active',
            render: (v: boolean) => (v ? <Tag color="green">{ta('common.active')}</Tag> : <Tag>{ta('common.inactive')}</Tag>),
          },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, k) =>
              canUpdate ? (
                <Button type="link" size="small" onClick={() => setEditing(k)}>
                  {t('action.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
      <KpiDrawer value={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

interface KpiForm {
  code: string;
  name: string;
  description?: string;
  category?: string;
  unit?: string;
  direction: string;
  defaultWeight?: number | null;
  active: boolean;
}

function KpiDrawer({ value, onClose }: { value: KpiView | 'new' | null; onClose: () => void }) {
  const { t: ta } = useTranslation(APPRAISAL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<KpiForm>();
  const save = useSaveKpi();
  const editing = value && value !== 'new' ? value : null;

  useEffect(() => {
    if (!value) return;
    form.resetFields();
    if (editing) form.setFieldsValue({ ...editing, description: editing.description ?? undefined, category: editing.category ?? undefined, unit: editing.unit ?? undefined });
    save.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [value, form]);

  const submit = async () => {
    let v: KpiForm;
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
          description: v.description?.trim() || null,
          category: v.category?.trim() || null,
          unit: v.unit?.trim() || null,
          direction: v.direction,
          defaultWeight: v.defaultWeight ?? null,
          active: v.active,
          version: editing?.version ?? null,
        },
      });
      fb.done(ta('kpis.saved'));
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
      title={editing ? ta('kpis.edit') : ta('kpis.new')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form form={form} layout="vertical" initialValues={{ direction: 'HIGHER_BETTER', active: true }}>
        <Form.Item name="code" label={ta('kpis.code')} rules={[...required, { max: 50 }]}>
          <Input disabled={!!editing} />
        </Form.Item>
        <Form.Item name="name" label={ta('kpis.name')} rules={[...required, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="category" label={ta('kpis.category')}>
          <Input />
        </Form.Item>
        <Form.Item name="unit" label={ta('kpis.unit')}>
          <Input />
        </Form.Item>
        <Form.Item name="direction" label={ta('kpis.direction')} rules={required}>
          <Select options={KPI_DIRECTIONS.map((d) => ({ value: d, label: ta(`directions.${d}`) }))} />
        </Form.Item>
        <Form.Item name="defaultWeight" label={ta('kpis.defaultWeight')}>
          <InputNumber min={0.01} max={100} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="description" label={ta('kpis.description')}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="active" label={ta('common.active')} valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
