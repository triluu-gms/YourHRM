import { Button, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Typography, Upload } from 'antd';
import { MinusCircleOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE } from '@/shared/format';
import { legalReferenceList } from '../legal-packs/api';
import { CONTENT_NS } from '../i18n';
import {
  FIELD_SECTIONS,
  FIELD_TYPES,
  OUTPUT_FORMATS,
  OWNER_MODULES,
  type TemplateDraft,
  type TemplateField,
  type TemplateRow,
} from './api';
import { useCreateTemplate, useUpdateTemplate } from './queries';

interface TemplateForm extends Omit<TemplateDraft, 'validFrom' | 'validTo' | 'legalReferences'> {
  validFrom: Dayjs;
  validTo?: Dayjs | null;
  references: { doc: string }[];
}

/** Reads an uploaded XSD as text (it travels in the draft's `xsd`). */
export function readText(file: Blob): Promise<string> {
  if (typeof file.text === 'function') return file.text();
  return new Promise((resolve, reject) => {
    const reader = new FileReader();
    reader.onload = () => resolve(String(reader.result));
    reader.onerror = () => reject(reader.error ?? new Error('read'));
    reader.readAsText(file);
  });
}

/** Draft or edit a template: header, validity, the field mapping and, for an XML form, its official XSD. */
export function TemplateDrawer({ template, onClose, onSaved }: { template?: TemplateRow; onClose: () => void; onSaved?: (t: TemplateRow) => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<TemplateForm>();
  const create = useCreateTemplate();
  const update = useUpdateTemplate(template?.id ?? '');
  const mutation = template ? update : create;
  const feedback = useFeedback();
  const format = Form.useWatch('outputFormat', form);
  const xsd = Form.useWatch('xsd', form);
  const initial: Partial<TemplateForm> = template
    ? {
        ...template,
        validFrom: dayjs(template.validFrom),
        validTo: template.validTo ? dayjs(template.validTo) : null,
        references: legalReferenceList(template.legalReferences).map((r) => ({ doc: r.doc })),
      }
    : { outputFormat: 'XML', ownerModule: 'pay', fields: [], references: [{ doc: '' }] };

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const body: TemplateDraft = {
      formCode: v.formCode.trim().toUpperCase(),
      templateVersion: v.templateVersion,
      ownerModule: v.ownerModule,
      titleVi: v.titleVi,
      titleEn: v.titleEn,
      outputFormat: v.outputFormat,
      validFrom: v.validFrom.format(ISO_DATE),
      validTo: v.validTo ? v.validTo.format(ISO_DATE) : null,
      fields: (v.fields ?? []).map((f: TemplateField) => ({ ...f, required: !!f.required, maxLength: f.maxLength ?? null, pattern: f.pattern || null, target: f.target || null })),
      xsd: v.outputFormat === 'XML' ? (v.xsd ?? null) : null,
      legalReferences: (v.references ?? []).filter((r) => r.doc?.trim()).map((r) => ({ doc: r.doc.trim() })),
    };
    try {
      const row = await mutation.mutateAsync(body);
      feedback.saved();
      onClose();
      onSaved?.(row);
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer open width={920} onClose={onClose} title={template ? t('tpl.edit') : t('tpl.new')} onSubmit={() => void submit()} submitting={mutation.isPending} error={mutation.error}>
      <Form form={form} layout="vertical" initialValues={initial}>
        <Space wrap align="start">
          <Form.Item name="formCode" label={t('tpl.formCode')} rules={[{ required: true, pattern: /^[A-Za-z0-9_]+$/, message: t('tpl.formCodeRule') }]}>
            <Input disabled={!!template} placeholder="05_KK" style={{ width: 160 }} />
          </Form.Item>
          <Form.Item name="templateVersion" label={t('tpl.templateVersion')} rules={[{ required: true, whitespace: true }]}>
            <Input placeholder="TT80-2021" style={{ width: 160 }} />
          </Form.Item>
          <Form.Item name="ownerModule" label={t('tpl.ownerModule')} rules={[{ required: true }]}>
            <Select style={{ width: 180 }} options={OWNER_MODULES.map((m) => ({ value: m, label: t(`tpl.module.${m}`) }))} />
          </Form.Item>
          <Form.Item name="outputFormat" label={t('tpl.outputFormat')} rules={[{ required: true }]}>
            <Select style={{ width: 120 }} options={OUTPUT_FORMATS.map((f) => ({ value: f, label: f }))} />
          </Form.Item>
        </Space>
        <Form.Item name="titleVi" label={t('tpl.titleVi')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="titleEn" label={t('tpl.titleEn')} rules={[{ required: true, whitespace: true }]}>
          <Input />
        </Form.Item>
        <Space wrap>
          <Form.Item name="validFrom" label={t('legal.validFrom')} rules={[{ required: true }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="validTo" label={t('legal.validToExclusive')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        <Typography.Text strong>{t('legal.references')}</Typography.Text>
        <Form.List name="references">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} align="baseline" style={{ display: 'flex', marginTop: 8 }}>
                  <Form.Item name={[f.name, 'doc']} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('legal.referenceDoc')} placeholder={t('legal.referenceDocPlaceholder')} style={{ width: 260 }} />
                  </Form.Item>
                  <MinusCircleOutlined aria-label={t('common.remove')} onClick={() => remove(f.name)} />
                </Space>
              ))}
              <Button type="dashed" size="small" onClick={() => add({ doc: '' })} icon={<PlusOutlined />} style={{ marginTop: 8, marginBottom: 16 }}>
                {t('legal.addReference')}
              </Button>
            </>
          )}
        </Form.List>

        <Typography.Title level={5}>{t('tpl.fields')}</Typography.Title>
        <Form.List name="fields">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} wrap align="baseline" style={{ display: 'flex', borderBottom: '1px solid #f0f0f0', paddingBottom: 4, marginBottom: 4 }}>
                  <Form.Item name={[f.name, 'key']} rules={[{ required: true, pattern: /^[a-z][a-z0-9_.]*$/, message: t('tpl.fieldKeyRule') }]} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('tpl.fieldKey')} placeholder={t('tpl.fieldKey')} style={{ width: 150 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'labelVi']} rules={[{ required: true }]} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('tpl.labelVi')} placeholder={t('tpl.labelVi')} style={{ width: 150 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'labelEn']} rules={[{ required: true }]} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('tpl.labelEn')} placeholder={t('tpl.labelEn')} style={{ width: 150 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'section']} initialValue="ROW" style={{ marginBottom: 0 }}>
                    <Select aria-label={t('tpl.section')} style={{ width: 110 }} options={FIELD_SECTIONS.map((s) => ({ value: s, label: t(`tpl.sectionValue.${s}`) }))} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'type']} initialValue="TEXT" style={{ marginBottom: 0 }}>
                    <Select aria-label={t('tpl.type')} style={{ width: 100 }} options={FIELD_TYPES.map((s) => ({ value: s, label: t(`tpl.typeValue.${s}`) }))} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'maxLength']} style={{ marginBottom: 0 }}>
                    <InputNumber aria-label={t('tpl.maxLength')} placeholder={t('tpl.maxLength')} min={1} style={{ width: 100 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'pattern']} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('tpl.pattern')} placeholder={t('tpl.pattern')} style={{ width: 120 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'target']} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('tpl.target')} placeholder={t('tpl.target')} style={{ width: 120 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'required']} valuePropName="checked" style={{ marginBottom: 0 }}>
                    <Checkbox>{t('tpl.required')}</Checkbox>
                  </Form.Item>
                  <MinusCircleOutlined aria-label={t('common.remove')} onClick={() => remove(f.name)} />
                </Space>
              ))}
              <Button type="dashed" onClick={() => add({ section: 'ROW', type: 'TEXT', required: false })} icon={<PlusOutlined />} style={{ marginBottom: 16 }}>
                {t('tpl.addField')}
              </Button>
            </>
          )}
        </Form.List>

        {format === 'XML' ? (
          <>
            <Typography.Title level={5}>{t('tpl.xsd')}</Typography.Title>
            <Space wrap style={{ marginBottom: 8 }}>
              <Upload
                accept=".xsd,application/xml,text/xml"
                showUploadList={false}
                beforeUpload={async (file) => {
                  form.setFieldValue('xsd', await readText(file));
                  return false;
                }}
              >
                <Button icon={<UploadOutlined />} aria-label={t('tpl.uploadXsd')}>
                  {t('tpl.uploadXsd')}
                </Button>
              </Upload>
              <Typography.Text type="secondary">{xsd ? t('tpl.xsdLoaded', { size: xsd.length }) : t('tpl.xsdMissing')}</Typography.Text>
            </Space>
            <Form.Item name="xsd" label={t('tpl.xsdContent')}>
              <Input.TextArea rows={6} style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </>
        ) : null}
      </Form>
    </FormDrawer>
  );
}
