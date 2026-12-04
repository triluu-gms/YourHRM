import { Button, Col, DatePicker, Form, Input, InputNumber, Row, Select, Space, Table, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { clean, fromExclusiveEnd, iso, PAY_NS, toExclusiveEnd } from '../../common';
import {
  KEY_TYPES,
  TABLE_KINDS,
  VALUE_TYPES,
  type LookupRow,
  type LookupTable,
  type LookupVersion,
  type RowBody,
  type TableKind,
} from './api';
import { useCreateTable, useSaveTableVersion, useUpdateTable } from './queries';
import { codeRule } from './forms';
import { FORMULAS_NS } from './i18n';

// ------------------------------------------------------------------------------------------------ table

interface TableValues {
  code?: string;
  nameVi: string;
  nameEn?: string;
  kind: TableKind;
  keyTypes: string[];
  valueType: string;
  status: 'ACTIVE' | 'INACTIVE';
}

/** A KEYED table (1–3 typed keys → one value) or a BANDS table (`[from, to)` → rate / fixed amount). */
export function LookupTableDrawer({
  table,
  onClose,
  onSaved,
}: {
  table?: LookupTable;
  onClose: () => void;
  onSaved?: (t: LookupTable) => void;
}) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<TableValues>();
  const create = useCreateTable();
  const update = useUpdateTable(table?.id ?? '');
  const editing = !!table;
  const mutation = editing ? update : create;
  const kind = Form.useWatch('kind', form);

  const submit = async () => {
    let v: TableValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const bands = v.kind === 'BANDS';
    try {
      const body = {
        code: editing ? table.code : (clean(v.code)?.toUpperCase() ?? null),
        nameVi: v.nameVi.trim(),
        nameEn: clean(v.nameEn),
        kind: v.kind,
        keyTypes: bands ? [] : v.keyTypes,
        valueType: bands ? 'DECIMAL' : v.valueType,
        status: editing ? v.status : null,
        version: table?.version ?? null,
      };
      const saved = editing ? await update.mutateAsync(body) : await create.mutateAsync(body);
      if (editing) fb.saved();
      else fb.created();
      onSaved?.(saved);
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={editing ? tf('table.editTitle', { code: table.code }) : tf('table.create')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
    >
      <Form<TableValues>
        form={form}
        layout="vertical"
        initialValues={
          table
            ? { ...table, nameEn: table.nameEn ?? undefined }
            : { kind: 'KEYED', keyTypes: ['TEXT'], valueType: 'DECIMAL', status: 'ACTIVE' }
        }
      >
        <Form.Item
          name="code"
          label={t('field.code')}
          rules={editing ? [] : [{ required: true, whitespace: true, message: tp('common.codeRequired') }, codeRule(tp('common.codeInvalid'))]}
        >
          <Input autoComplete="off" disabled={editing} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="nameVi" label={t('field.nameVi')} rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('field.nameEn')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="kind" label={tf('table.kind')} extra={tf(`table.kindHint.${kind ?? 'KEYED'}`)}>
          <Select disabled={editing} options={TABLE_KINDS.map((k) => ({ value: k, label: tf(`table.kindName.${k}`) }))} />
        </Form.Item>
        {kind !== 'BANDS' ? (
          <>
            <Form.Item
              name="keyTypes"
              label={tf('table.keyTypes')}
              extra={tf('table.keyTypesHint')}
              rules={[
                {
                  validator: (_, v?: string[]) =>
                    v && v.length >= 1 && v.length <= 3 ? Promise.resolve() : Promise.reject(new Error(tf('table.keyTypesInvalid'))),
                },
              ]}
            >
              <KeyTypesInput disabled={editing} />
            </Form.Item>
            <Form.Item name="valueType" label={tf('table.valueType')}>
              <Select disabled={editing} options={VALUE_TYPES.map((v) => ({ value: v, label: tf(`resultType.${v}`) }))} />
            </Form.Item>
          </>
        ) : null}
        {editing ? (
          <Form.Item name="status" label={t('field.status')}>
            <Select options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))} />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

/** Ordered list of 1–3 key types (order matters: it is the argument order of `LOOKUP`). */
function KeyTypesInput({ value = [], onChange, disabled }: { value?: string[]; onChange?: (v: string[]) => void; disabled?: boolean }) {
  const { t: tf } = useTranslation(FORMULAS_NS);
  return (
    <Space wrap>
      {value.map((k, i) => (
        <Space.Compact key={i}>
          <Select
            aria-label={tf('table.keyN', { n: i + 1 })}
            disabled={disabled}
            style={{ width: 130 }}
            value={k}
            onChange={(nv) => onChange?.(value.map((x, j) => (j === i ? nv : x)))}
            options={KEY_TYPES.map((x) => ({ value: x, label: tf(`resultType.${x}`) }))}
          />
          {value.length > 1 && !disabled ? (
            <Button icon={<DeleteOutlined />} aria-label={tf('table.removeKey')} onClick={() => onChange?.(value.filter((_, j) => j !== i))} />
          ) : null}
        </Space.Compact>
      ))}
      {value.length < 3 && !disabled ? (
        <Button icon={<PlusOutlined />} onClick={() => onChange?.([...value, 'TEXT'])}>
          {tf('table.addKey')}
        </Button>
      ) : null}
    </Space>
  );
}

// ------------------------------------------------------------------------------------------------ version + rows

interface RowValues {
  keys?: string[];
  value?: string;
  from?: number | null;
  to?: number | null;
  rate?: number | null;
  fixed?: number | null;
}

interface VersionValues {
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  rows: RowValues[];
}

function toRowValues(r: LookupRow): RowValues {
  return {
    keys: r.keys ?? undefined,
    value: r.value === null || r.value === undefined ? undefined : String(r.value),
    from: r.from ?? null,
    to: r.to ?? null,
    rate: r.rate ?? null,
    fixed: r.fixed ?? null,
  };
}

/** A new DRAFT version (empty, or a copy of another version) or a change to a DRAFT and its rows. */
export function LookupVersionDrawer({
  table,
  version,
  copyFrom,
  onClose,
}: {
  table: LookupTable;
  version?: LookupVersion;
  copyFrom?: LookupVersion;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<VersionValues>();
  const save = useSaveTableVersion(table.id);
  const bands = table.kind === 'BANDS';
  const source = version ?? copyFrom;

  const submit = async () => {
    let v: VersionValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const rows: RowBody[] = (v.rows ?? []).map((r) =>
      bands
        ? { from: r.from ?? null, to: r.to ?? null, rate: r.rate ?? null, fixed: r.fixed ?? null }
        : { keys: (r.keys ?? []).map((k) => (k ?? '').trim()), value: clean(r.value) },
    );
    try {
      await save.mutateAsync({
        versionId: version?.id,
        body: {
          validFrom: iso(v.validFrom) as string,
          validTo: toExclusiveEnd(v.lastDay),
          rows,
          version: version?.version ?? null,
        },
      });
      if (version) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  const emptyRow: RowValues = bands ? {} : { keys: table.keyTypes.map(() => '') };

  return (
    <FormDrawer
      open
      onClose={onClose}
      width={900}
      title={version ? tf('tableVersion.editTitle', { code: table.code, no: version.versionNo }) : tf('tableVersion.createTitle', { code: table.code })}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<VersionValues>
        form={form}
        layout="vertical"
        initialValues={{
          validFrom: version ? dayjs(version.validFrom) : dayjs().startOf('month'),
          lastDay: version ? fromExclusiveEnd(version.validTo) : null,
          rows: source ? source.rows.map(toRowValues) : [emptyRow],
        }}
      >
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true, message: tp('common.validFromRequired') }]}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="lastDay" label={tp('common.lastDay')} extra={tp('common.lastDayHint')}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        <Typography.Paragraph type="secondary">{tf(bands ? 'tableVersion.bandsHint' : 'tableVersion.keyedHint')}</Typography.Paragraph>
        <Form.List name="rows">
          {(fields, { add, remove }) => (
            <>
              <Table
                size="small"
                pagination={false}
                rowKey="key"
                dataSource={fields}
                columns={[
                  { title: '#', key: 'no', width: 50, render: (_, __, i) => i + 1 },
                  ...(bands
                    ? (['from', 'to', 'rate', 'fixed'] as const).map((col) => ({
                        title: tf(`tableVersion.${col}`),
                        key: col,
                        render: (_: unknown, f: (typeof fields)[number]) => (
                          <Form.Item name={[f.name, col]} style={{ margin: 0 }}>
                            <InputNumber aria-label={tf(`tableVersion.${col}`)} style={{ width: '100%' }} />
                          </Form.Item>
                        ),
                      }))
                    : [
                        ...table.keyTypes.map((kt, ki) => ({
                          title: `${tf('table.keyN', { n: ki + 1 })} (${tf(`resultType.${kt}`)})`,
                          key: `k${ki}`,
                          render: (_: unknown, f: (typeof fields)[number]) => (
                            <Form.Item
                              name={[f.name, 'keys', ki]}
                              style={{ margin: 0 }}
                              rules={[{ required: true, whitespace: true, message: tf('tableVersion.keyRequired') }]}
                            >
                              <Input aria-label={tf('table.keyN', { n: ki + 1 })} />
                            </Form.Item>
                          ),
                        })),
                        {
                          title: `${tf('tableVersion.value')} (${tf(`resultType.${table.valueType}`)})`,
                          key: 'value',
                          render: (_: unknown, f: (typeof fields)[number]) => (
                            <Form.Item name={[f.name, 'value']} style={{ margin: 0 }} rules={[{ required: true, whitespace: true, message: tf('tableVersion.valueRequired') }]}>
                              <Input aria-label={tf('tableVersion.value')} />
                            </Form.Item>
                          ),
                        },
                      ]),
                  {
                    title: '',
                    key: 'remove',
                    width: 50,
                    render: (_: unknown, f: (typeof fields)[number]) => (
                      <Button size="small" type="text" danger icon={<DeleteOutlined />} aria-label={t('action.delete')} onClick={() => remove(f.name)} />
                    ),
                  },
                ]}
              />
              <Button style={{ marginTop: 8 }} icon={<PlusOutlined />} onClick={() => add(emptyRow)}>
                {tf('tableVersion.addRow')}
              </Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}
