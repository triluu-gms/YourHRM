import { Alert, Button, Checkbox, Form, Input, InputNumber, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useEffect, useMemo, useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { CorePermissions as P } from '../../permissions';
import {
  CUSTOM_FIELD_TYPES,
  MASK_STYLES,
  PII_CLASSES,
  customFieldProblems,
  useCodeLists,
  useCustomFieldTargets,
  useCustomFields,
  useSaveCustomField,
  type CustomFieldDefinition,
  type CustomFieldInput,
} from './p2Api';
import { CONFIG_P2_NS } from './p2i18n';

const PII_COLOUR: Record<string, string> = { P0: 'default', P1: 'blue', P2: 'orange', P3: 'red' };

/** Custom field definitions per target entity (BR-CORE-086): type, validation, PII class, masking, exposure. */
export function CustomFieldsPage() {
  const { t, i18n } = useTranslation(CONFIG_P2_NS);
  const canManage = usePermission(P.CUSTOM_FIELD_MANAGE);
  const targets = useCustomFieldTargets();
  const fields = useCustomFields();
  const [target, setTarget] = useState<string | undefined>();
  const [editing, setEditing] = useState<CustomFieldDefinition | 'new' | null>(null);
  const en = i18n.language.startsWith('en');
  const targetLabel = useMemo(() => {
    const m = new Map<string, string>();
    (targets.data ?? []).forEach((x) => m.set(`${x.schema}.${x.table}`, en ? x.labelEn : x.labelVi));
    return m;
  }, [targets.data, en]);
  const rows = (fields.data ?? []).filter((f) => !target || `${f.targetSchema}.${f.targetTable}` === target);

  return (
    <div>
      <PageHeader
        title={t('customFields.title')}
        subTitle={t('customFields.subtitle')}
        extra={
          canManage ? (
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {t('customFields.add')}
            </Button>
          ) : null
        }
      />
      <Select
        allowClear
        aria-label={t('customFields.field.target')}
        placeholder={t('customFields.allTargets')}
        style={{ width: 260, marginBottom: 12 }}
        value={target}
        onChange={setTarget}
        options={[...targetLabel.entries()].map(([value, label]) => ({ value, label }))}
      />
      <DataTable<CustomFieldDefinition>
        data={rows}
        isLoading={fields.isLoading}
        error={fields.error}
        columns={[
          { title: t('customFields.field.target'), key: 'target', render: (_, f) => targetLabel.get(`${f.targetSchema}.${f.targetTable}`) ?? f.targetTable },
          { title: t('customFields.field.code'), dataIndex: 'code' },
          { title: t('customFields.field.label'), key: 'label', render: (_, f) => (en ? f.labelEn : f.labelVi) },
          { title: t('customFields.field.dataType'), dataIndex: 'dataType', render: (v: string) => t(`customFields.type.${v}`) },
          {
            title: t('customFields.field.piiClass'),
            dataIndex: 'piiClass',
            render: (v: string) => <Tag color={PII_COLOUR[v]}>{v}</Tag>,
          },
          {
            title: t('customFields.field.exposure'),
            key: 'exposure',
            render: (_, f) => (
              <Space size={4}>
                {f.required ? <Tag>{t('customFields.required')}</Tag> : null}
                {f.exportable ? <Tag>{t('customFields.exportable')}</Tag> : null}
                {f.reportable ? <Tag>{t('customFields.reportable')}</Tag> : null}
              </Space>
            ),
          },
          { title: t('customFields.field.status'), dataIndex: 'status', render: (v: string) => <StatusTag status={v} /> },
          {
            key: 'actions',
            render: (_, f) =>
              canManage ? (
                <Button size="small" onClick={() => setEditing(f)}>
                  {t('customFields.edit')}
                </Button>
              ) : null,
          },
        ]}
      />
      <FieldDrawer field={editing} onClose={() => setEditing(null)} />
    </div>
  );
}

interface FormValues extends CustomFieldInput {
  target?: string;
  regex?: string;
  min?: number | null;
  max?: number | null;
  maxLength?: number | null;
}

function FieldDrawer({ field, onClose }: { field: CustomFieldDefinition | 'new' | null; onClose: () => void }) {
  const { t, i18n } = useTranslation(CONFIG_P2_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<FormValues>();
  const save = useSaveCustomField();
  const targets = useCustomFieldTargets();
  const lists = useCodeLists();
  const existing = field && field !== 'new' ? field : null;
  const values = Form.useWatch([], form) as FormValues | undefined;
  const problems = values ? customFieldProblems(values) : [];
  const en = i18n.language.startsWith('en');

  useEffect(() => {
    if (!field) return;
    form.resetFields();
    if (existing) {
      const v = existing.validation ?? {};
      const { validation: _v, ...plain } = existing;
      form.setFieldsValue({
        ...plain,
        target: `${existing.targetSchema}.${existing.targetTable}`,
        regex: typeof v.regex === 'string' ? v.regex : undefined,
        min: typeof v.min === 'number' ? v.min : null,
        max: typeof v.max === 'number' ? v.max : null,
        maxLength: typeof v.maxLength === 'number' ? v.maxLength : null,
      });
    }
  }, [field, existing, form]);

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const [targetSchema, targetTable] = (v.target ?? '').split('.');
    const validation: Record<string, unknown> = {};
    if (v.regex) validation.regex = v.regex;
    if (v.min != null) validation.min = v.min;
    if (v.max != null) validation.max = v.max;
    if (v.maxLength != null) validation.maxLength = v.maxLength;
    const { target: _t, regex: _r, min: _min, max: _max, maxLength: _ml, ...rest } = v;
    try {
      await save.mutateAsync({
        id: existing?.id,
        body: { ...rest, targetSchema, targetTable, validation, version: existing?.version },
      });
      fb.done(t('customFields.saved'));
      onClose();
    } catch {
      /* drawer alert */
    }
  };

  const required = [{ required: true, message: t('customFields.requiredField') }];
  return (
    <FormDrawer
      open={field !== null}
      onClose={onClose}
      title={existing ? t('customFields.edit') : t('customFields.add')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={560}
    >
      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={{ dataType: 'TEXT', piiClass: 'P1', exportable: true, reportable: false, required: false, status: 'ACTIVE', sortOrder: 100 }}
      >
        <Form.Item name="target" label={t('customFields.field.target')} rules={required}>
          <Select
            disabled={!!existing}
            options={(targets.data ?? []).map((x) => ({ value: `${x.schema}.${x.table}`, label: en ? x.labelEn : x.labelVi }))}
          />
        </Form.Item>
        <Form.Item name="code" label={t('customFields.field.code')} extra={t('customFields.codeHint')} rules={required}>
          <Input disabled={!!existing} />
        </Form.Item>
        <Form.Item name="labelVi" label={t('customFields.field.labelVi')} rules={required}>
          <Input />
        </Form.Item>
        <Form.Item name="labelEn" label={t('customFields.field.labelEn')} rules={required}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="dataType" label={t('customFields.field.dataType')} rules={required}>
            <Select style={{ width: 160 }} disabled={!!existing} options={CUSTOM_FIELD_TYPES.map((v) => ({ value: v, label: t(`customFields.type.${v}`) }))} />
          </Form.Item>
          <Form.Item name="piiClass" label={t('customFields.field.piiClass')} rules={required}>
            <Select style={{ width: 120 }} disabled={!!existing} options={PII_CLASSES.map((v) => ({ value: v, label: v }))} />
          </Form.Item>
          <Form.Item name="maskStyle" label={t('customFields.field.maskStyle')}>
            <Select allowClear style={{ width: 140 }} options={MASK_STYLES.map((v) => ({ value: v, label: t(`customFields.mask.${v}`) }))} />
          </Form.Item>
        </Space>
        {values?.dataType === 'CODE' ? (
          <Form.Item name="codeListCode" label={t('customFields.field.codeList')} rules={required}>
            <Select showSearch options={(lists.data ?? []).map((l) => ({ value: l.listCode, label: l.listCode }))} />
          </Form.Item>
        ) : null}
        {values?.dataType === 'TEXT' ? (
          <Space wrap>
            <Form.Item name="regex" label={t('customFields.field.regex')}>
              <Input style={{ width: 240 }} />
            </Form.Item>
            <Form.Item name="maxLength" label={t('customFields.field.maxLength')}>
              <InputNumber min={1} max={4000} />
            </Form.Item>
          </Space>
        ) : null}
        {values?.dataType === 'NUMBER' ? (
          <Space wrap>
            <Form.Item name="min" label={t('customFields.field.min')}>
              <InputNumber />
            </Form.Item>
            <Form.Item name="max" label={t('customFields.field.max')}>
              <InputNumber />
            </Form.Item>
          </Space>
        ) : null}
        <Form.Item name="viewPermission" label={t('customFields.field.viewPermission')} extra={t('customFields.permissionHint')}>
          <Input />
        </Form.Item>
        <Form.Item name="editPermission" label={t('customFields.field.editPermission')}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="required" valuePropName="checked">
            <Checkbox>{t('customFields.required')}</Checkbox>
          </Form.Item>
          <Form.Item name="exportable" valuePropName="checked">
            <Checkbox>{t('customFields.exportable')}</Checkbox>
          </Form.Item>
          <Form.Item name="reportable" valuePropName="checked">
            <Checkbox>{t('customFields.reportable')}</Checkbox>
          </Form.Item>
        </Space>
        <Space wrap>
          <Form.Item name="sortOrder" label={t('customFields.field.sortOrder')}>
            <InputNumber min={0} />
          </Form.Item>
          <Form.Item name="status" label={t('customFields.field.status')}>
            <Select style={{ width: 140 }} options={['ACTIVE', 'INACTIVE'].map((v) => ({ value: v, label: <StatusTag status={v} /> }))} />
          </Form.Item>
        </Space>
      </Form>
      {problems.length ? (
        <Alert type="warning" showIcon message={problems.map((p) => t(`customFields.problem.${p}`)).join(' · ')} />
      ) : null}
    </FormDrawer>
  );
}
