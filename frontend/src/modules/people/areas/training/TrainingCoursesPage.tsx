import { useEffect, useState } from 'react';
import { Button, Form, Input, InputNumber, Select, Space, Switch, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, MoneyInput, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { formatMoney } from '@/shared/format';
import { applyFieldErrors, CodeValueSelect } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { DELIVERY_MODES, type CourseView } from './api';
import { useAllCourses, useSaveCourse } from './queries';
import { TRAINING_NS } from './i18n';

/** Course catalogue (BR-PPL-100): internal / external courses, cost, validity, certificate and safety training. */
export function TrainingCoursesPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const canUpdate = usePermission(P.TRAINING_UPDATE);
  const query = useAllCourses();
  const [editing, setEditing] = useState<CourseView | 'new' | null>(null);

  return (
    <div>
      <PageHeader
        title={tt('courses.title')}
        subTitle={tt('courses.intro')}
        extra={
          canUpdate ? (
            <Button type="primary" onClick={() => setEditing('new')}>
              {tt('courses.new')}
            </Button>
          ) : null
        }
      />
      <DataTable<CourseView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: tt('courses.empty') }}
        columns={[
          { title: tt('courses.code'), dataIndex: 'code' },
          { title: tt('courses.name'), dataIndex: 'name' },
          { title: tt('courses.category'), dataIndex: 'category', render: (v: string | null) => v ?? '—' },
          { title: tt('courses.deliveryMode'), dataIndex: 'deliveryMode', render: (v: string) => tt(`deliveryModes.${v}`, { defaultValue: v }) },
          { title: tt('courses.duration'), dataIndex: 'durationHours', align: 'right', render: (v: number | null) => v ?? '—' },
          {
            title: tt('courses.cost'),
            dataIndex: 'defaultCostAmount',
            align: 'right',
            render: (v: number | null, c) => (v == null ? '—' : formatMoney(v, c.currencyCode ?? 'VND')),
          },
          { title: tt('courses.validity'), dataIndex: 'validityMonths', align: 'right', render: (v: number | null) => v ?? '—' },
          {
            title: tt('courses.flags'),
            key: 'flags',
            render: (_, c) => (
              <Space size={4}>
                {c.issuesCertificate && <Tag color="blue">{tt('courses.certificate')}</Tag>}
                {c.safetyTraining && <Tag color="orange">{tt('courses.safety')}</Tag>}
              </Space>
            ),
          },
          {
            title: t('field.status'),
            dataIndex: 'active',
            render: (v: boolean) => (v ? <Tag color="green">{tt('courses.active')}</Tag> : <Tag>{tt('courses.inactive')}</Tag>),
          },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, c) =>
              canUpdate ? (
                <Button type="link" size="small" onClick={() => setEditing(c)}>
                  {t('action.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
      <CourseDrawer value={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

interface CourseForm {
  code: string;
  name: string;
  category?: string;
  deliveryMode: string;
  provider?: string;
  durationHours?: number | null;
  defaultCostAmount?: number | null;
  validityMonths?: number | null;
  issuesCertificate: boolean;
  certificateTypeCode?: string;
  safetyTraining: boolean;
  safetyGroupCode?: string;
  description?: string;
  active: boolean;
}

const blank = (s?: string | null) => (s && s.trim() ? s.trim() : null);

function CourseDrawer({ value, onClose }: { value: CourseView | 'new' | null; onClose: () => void }) {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CourseForm>();
  const save = useSaveCourse();
  const editing = value && value !== 'new' ? value : null;
  const cert = Form.useWatch('issuesCertificate', form);
  const safety = Form.useWatch('safetyTraining', form);

  useEffect(() => {
    if (!value) return;
    form.resetFields();
    if (editing)
      form.setFieldsValue({
        code: editing.code,
        name: editing.name,
        category: editing.category ?? undefined,
        deliveryMode: editing.deliveryMode,
        provider: editing.provider ?? undefined,
        durationHours: editing.durationHours ?? null,
        defaultCostAmount: editing.defaultCostAmount ?? null,
        validityMonths: editing.validityMonths ?? null,
        issuesCertificate: !!editing.issuesCertificate,
        certificateTypeCode: editing.certificateTypeCode ?? undefined,
        safetyTraining: !!editing.safetyTraining,
        safetyGroupCode: editing.safetyGroupCode ?? undefined,
        description: editing.description ?? undefined,
        active: editing.active,
      });
    save.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [value, form]);

  const submit = async () => {
    let v: CourseForm;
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
          category: blank(v.category),
          deliveryMode: v.deliveryMode,
          provider: blank(v.provider),
          durationHours: v.durationHours ?? null,
          defaultCostAmount: v.defaultCostAmount ?? null,
          currencyCode: editing?.currencyCode ?? 'VND',
          validityMonths: v.validityMonths ?? null,
          issuesCertificate: !!v.issuesCertificate,
          certificateTypeCode: v.issuesCertificate ? blank(v.certificateTypeCode) : null,
          safetyTraining: !!v.safetyTraining,
          safetyGroupCode: v.safetyTraining ? blank(v.safetyGroupCode) : null,
          description: blank(v.description),
          active: v.active,
          version: editing?.version ?? null,
        },
      });
      fb.done(tt('courses.saved'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: tt('sessions.required') }];
  return (
    <FormDrawer
      open={!!value}
      onClose={onClose}
      title={editing ? tt('courses.edit') : tt('courses.new')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form form={form} layout="vertical" initialValues={{ deliveryMode: 'INTERNAL', issuesCertificate: false, safetyTraining: false, active: true }}>
        <Form.Item name="code" label={tt('courses.code')} rules={[...required, { max: 50 }]}>
          <Input disabled={!!editing} />
        </Form.Item>
        <Form.Item name="name" label={tt('courses.name')} rules={[...required, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="category" label={tt('courses.category')}>
          <Input />
        </Form.Item>
        <Form.Item name="deliveryMode" label={tt('courses.deliveryMode')} rules={required}>
          <Select options={DELIVERY_MODES.map((m) => ({ value: m, label: tt(`deliveryModes.${m}`) }))} />
        </Form.Item>
        <Form.Item name="provider" label={tt('courses.provider')}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="durationHours" label={tt('courses.duration')}>
            <InputNumber min={0.5} step={0.5} />
          </Form.Item>
          <Form.Item name="validityMonths" label={tt('courses.validity')}>
            <InputNumber min={1} precision={0} />
          </Form.Item>
        </Space>
        <Form.Item name="defaultCostAmount" label={tt('courses.cost')}>
          <MoneyInput />
        </Form.Item>
        <Form.Item name="issuesCertificate" label={tt('courses.issuesCertificate')} valuePropName="checked">
          <Switch />
        </Form.Item>
        {cert && (
          <Form.Item name="certificateTypeCode" label={tt('courses.certificateType')} rules={required}>
            <CodeValueSelect list="CERTIFICATE_TYPE" />
          </Form.Item>
        )}
        <Form.Item name="safetyTraining" label={tt('courses.safetyTraining')} valuePropName="checked">
          <Switch />
        </Form.Item>
        {safety && (
          <Form.Item name="safetyGroupCode" label={tt('courses.safetyGroup')}>
            <Select allowClear options={['1', '2', '3', '4', '5', '6'].map((g) => ({ value: g, label: tt('courses.safetyGroupN', { n: g }) }))} />
          </Form.Item>
        )}
        <Form.Item name="description" label={tt('courses.description')}>
          <Input.TextArea rows={3} />
        </Form.Item>
        <Form.Item name="active" label={tt('courses.active')} valuePropName="checked">
          <Switch />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
