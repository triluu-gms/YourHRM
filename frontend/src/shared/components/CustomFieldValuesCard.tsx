import { useEffect, useState } from 'react';
import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Select, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem, http, type UUID } from '../api';
import { DATE_FORMAT, ISO_DATE } from '../format';
import { DescriptionList } from './DescriptionList';
import { FormDrawer } from './FormDrawer';
import { useFeedback } from './useFeedback';

/**
 * BR-CORE-086 (P2C Dev1): the tenant's custom fields of one record — read view plus an edit drawer. Any module's
 * detail page embeds it with its own `schema`/`table` (the target registered in Core's custom-field catalogue); the
 * server checks the record's view/edit permission in scope and each field's own permission, and masks values.
 */
export interface CustomFieldMeta {
  code: string;
  labelVi: string;
  labelEn?: string | null;
  dataType: 'TEXT' | 'NUMBER' | 'DATE' | 'BOOL' | 'CODE';
  codeListCode?: string | null;
  required: boolean;
  piiClass?: string | null;
  maskStyle?: string | null;
  validation?: Record<string, unknown> | null;
  sortOrder: number;
}

export interface CustomFieldValue {
  value: unknown;
  display?: string | null;
  masked: boolean;
}

/** `CustomFieldController.RecordValues`. */
export interface CustomFieldRecordValues {
  fields: CustomFieldMeta[];
  values: Record<string, CustomFieldValue>;
}

interface CodeValueOption {
  valueCode: string;
  nameVi?: string | null;
  nameEn?: string | null;
}

const path = (schema: string, table: string, recordId: UUID) =>
  `/core/custom-field-values/${encodeURIComponent(schema)}/${encodeURIComponent(table)}/${recordId}`;

export const customFieldValuesApi = {
  get: (schema: string, table: string, recordId: UUID) => http.get<CustomFieldRecordValues>(path(schema, table, recordId)),
  save: (schema: string, table: string, recordId: UUID, values: Record<string, unknown>) =>
    http.put<CustomFieldRecordValues>(path(schema, table, recordId), values),
};

const key = (schema: string, table: string, recordId: UUID) => ['core', 'custom-field-values', schema, table, recordId] as const;

/** Form value → API value; empty becomes null (which clears the stored value). */
export function toApiValue(field: Pick<CustomFieldMeta, 'dataType'>, v: unknown): unknown {
  if (v === undefined || v === null || v === '') return null;
  if (field.dataType === 'DATE') return dayjs.isDayjs(v) ? (v as Dayjs).format(ISO_DATE) : v;
  if (field.dataType === 'NUMBER') return String(v);
  return v;
}

/** API value → form value. */
export function toFormValue(field: Pick<CustomFieldMeta, 'dataType'>, value: CustomFieldValue | undefined): unknown {
  if (!value || value.masked || value.value === null || value.value === undefined) return undefined;
  if (field.dataType === 'DATE') return dayjs(String(value.value));
  if (field.dataType === 'NUMBER') return Number(value.value);
  return value.value;
}

/**
 * Only the fields whose value differs from what was loaded, so a masked value the user could not see (loaded as
 * empty) is never overwritten unless they type a new one.
 */
export function changedValues(
  fields: CustomFieldMeta[],
  form: Record<string, unknown>,
  loaded: Record<string, CustomFieldValue>,
): Record<string, unknown> {
  const out: Record<string, unknown> = {};
  for (const f of fields) {
    const now = toApiValue(f, form[f.code]);
    const before = toApiValue(f, toFormValue(f, loaded[f.code]));
    if (now !== before) out[f.code] = now;
  }
  return out;
}

function label(f: CustomFieldMeta, lang: string) {
  return (lang.startsWith('en') ? f.labelEn : f.labelVi) || f.labelVi;
}

/** Props antd's Form.Item injects into its child; a wrapper must pass them on or the field is not controlled. */
interface ControlProps {
  id?: string;
  value?: never;
  onChange?: (v: unknown) => void;
}

function CodeSelect({ listCode, ...control }: { listCode: string } & ControlProps) {
  const { i18n } = useTranslation();
  const codes = useQuery({
    queryKey: ['core', 'master-data', 'code-lists', listCode, 'values', { q: '', includeInactive: false }],
    queryFn: () => http.get<CodeValueOption[]>(`/core/master-data/code-lists/${encodeURIComponent(listCode)}/values`),
  });
  return (
    <Select
      {...control}
      allowClear
      showSearch
      optionFilterProp="label"
      loading={codes.isLoading}
      options={(codes.data ?? []).map((c) => ({
        value: c.valueCode,
        label: `${c.valueCode} – ${(i18n.language.startsWith('en') ? c.nameEn : c.nameVi) || c.nameVi || ''}`,
      }))}
    />
  );
}

function FieldInput({ field, ...control }: { field: CustomFieldMeta } & ControlProps) {
  switch (field.dataType) {
    case 'NUMBER':
      return <InputNumber {...control} style={{ width: '100%' }} />;
    case 'DATE':
      return <DatePicker {...control} format={DATE_FORMAT} style={{ width: '100%' }} />;
    case 'CODE':
      return <CodeSelect {...control} listCode={field.codeListCode ?? ''} />;
    default: {
      const max = typeof field.validation?.maxLength === 'number' ? field.validation.maxLength : undefined;
      return <Input {...control} maxLength={max} />;
    }
  }
}

export function CustomFieldValuesCard({
  schema,
  table,
  recordId,
  readOnly = false,
}: {
  schema: string;
  table: string;
  recordId: UUID;
  readOnly?: boolean;
}) {
  const { t, i18n } = useTranslation();
  const fb = useFeedback();
  const qc = useQueryClient();
  const [open, setOpen] = useState(false);
  const [form] = Form.useForm<Record<string, unknown>>();
  const query = useQuery({
    queryKey: key(schema, table, recordId),
    queryFn: () => customFieldValuesApi.get(schema, table, recordId),
    retry: false,
  });
  const save = useMutation({
    mutationFn: (values: Record<string, unknown>) => customFieldValuesApi.save(schema, table, recordId, values),
    onSuccess: (data) => qc.setQueryData(key(schema, table, recordId), data),
  });
  const fields = [...(query.data?.fields ?? [])].sort((a, b) => a.sortOrder - b.sortOrder);

  useEffect(() => {
    if (open && query.data) {
      form.resetFields();
      form.setFieldsValue(
        Object.fromEntries(fields.map((f) => [f.code, toFormValue(f, query.data.values[f.code])])) as Record<string, never>,
      );
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open, query.data]);

  // no fields defined for this target, or no right to read the record: show nothing
  if (query.isError || (query.isSuccess && fields.length === 0) || query.isLoading) return null;

  const submit = async () => {
    let values: Record<string, unknown>;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    const body = changedValues(fields, values, query.data?.values ?? {});
    if (Object.keys(body).length === 0) {
      setOpen(false);
      return;
    }
    try {
      await save.mutateAsync(body);
      fb.saved();
      setOpen(false);
    } catch (error) {
      // invalid-custom-field-values carries a map code → message
      const errors: unknown = error instanceof ApiProblem ? error.problem.errors : undefined;
      if (errors && typeof errors === 'object' && !Array.isArray(errors)) {
        form.setFields(Object.entries(errors as Record<string, string>).map(([name, msg]) => ({ name, errors: [msg] })));
      }
    }
  };

  const display = (f: CustomFieldMeta) => {
    const v = query.data?.values[f.code];
    if (!v || (v.value === null && !v.masked)) return null;
    if (v.masked) return <Typography.Text type="secondary">{v.display || t('common.masked')}</Typography.Text>;
    if (f.dataType === 'BOOL') return v.value ? t('common.yes') : t('common.no');
    if (f.dataType === 'DATE') return dayjs(String(v.value)).format(DATE_FORMAT);
    return v.display ?? String(v.value);
  };

  return (
    <Card
      title={t('common.customFields')}
      style={{ marginBottom: 16 }}
      extra={
        readOnly ? null : (
          <Button onClick={() => setOpen(true)} disabled={save.isPending}>
            {t('action.edit')}
          </Button>
        )
      }
    >
      <DescriptionList column={2} items={fields.map((f) => ({ label: label(f, i18n.language), value: display(f) }))} />
      <FormDrawer
        open={open}
        onClose={() => setOpen(false)}
        title={t('common.customFields')}
        onSubmit={() => void submit()}
        submitting={save.isPending}
        error={save.error}
        width={480}
      >
        <Form form={form} layout="vertical">
          {fields.map((f) => {
            const masked = !!query.data?.values[f.code]?.masked;
            return (
              <Form.Item
                key={f.code}
                name={f.code}
                label={label(f, i18n.language)}
                valuePropName={f.dataType === 'BOOL' ? 'checked' : 'value'}
                extra={masked ? t('common.customFieldMaskedHint') : undefined}
                rules={f.required && !masked ? [{ required: true, message: t('common.customFieldRequired') }] : []}
              >
                {f.dataType === 'BOOL' ? <Checkbox /> : <FieldInput field={f} />}
              </Form.Item>
            );
          })}
        </Form>
      </FormDrawer>
    </Card>
  );
}
