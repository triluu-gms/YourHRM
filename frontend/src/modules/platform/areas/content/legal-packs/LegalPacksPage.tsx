import { useState } from 'react';
import { Button, DatePicker, Form, Input, Select, Space, Switch, Tabs, Tag, Typography } from 'antd';
import { MinusCircleOutlined, PlusOutlined } from '@ant-design/icons';
import { useNavigate } from '@tanstack/react-router';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { DataTable, FormDrawer, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE, formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import {
  OVERRIDE_LEVELS,
  OVERRIDE_RULES,
  SCALAR_TYPES,
  VALUE_TYPES,
  legalReferenceList,
  type NewDefinition,
  type PackView,
  type ParamDefinition,
} from './api';
import { useCreatePack, useDefine, useDefinitions, usePacks } from './queries';

/** Legal parameter packs: the pack history (every version, US-SAAS-032) and the key catalogue (US-SAAS-030). */
export function LegalPacksPage() {
  const { t } = useTranslation(CONTENT_NS);
  return (
    <div>
      <PageHeader title={t('legal.title')} subTitle={t('legal.subTitle')} />
      <Tabs
        items={[
          { key: 'packs', label: t('legal.tabPacks'), children: <PacksTab /> },
          { key: 'definitions', label: t('legal.tabDefinitions'), children: <DefinitionsTab /> },
        ]}
      />
    </div>
  );
}

function PacksTab() {
  const { t } = useTranslation(CONTENT_NS);
  const labels = useStatusLabels();
  const navigate = useNavigate();
  const q = usePacks();
  const [open, setOpen] = useState(false);
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <RoleGate anyOf={R.LEGAL_AUTHOR}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('legal.newPack')}
          </Button>
        </RoleGate>
      </Space>
      <DataTable<PackView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        onRow={(p) => ({ onClick: () => void navigate({ to: '/platform/legal-packs/$packId', params: { packId: p.id } }), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('legal.version'), dataIndex: 'version', render: (v: number, p) => `${p.packCode} v${v}` },
          { title: t('legal.packTitle'), dataIndex: 'title' },
          {
            title: t('legal.references'),
            dataIndex: 'legalReferences',
            render: (r: unknown) => legalReferenceList(r).map((x) => <Tag key={x.doc}>{x.doc}</Tag>),
          },
          { title: t('common.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={labels} /> },
          { title: t('legal.testSuiteRef'), dataIndex: 'testSuiteRef', render: (s?: string | null) => s ?? '—' },
          { title: t('legal.publishedAt'), dataIndex: 'publishedAt', render: (d?: string | null) => (d ? formatDateTime(d) : '—') },
        ]}
      />
      <CreatePackDrawer open={open} onClose={() => setOpen(false)} />
    </>
  );
}

interface PackForm {
  title: string;
  copyFromCurrent: boolean;
  references: { doc: string; issued?: Dayjs | null }[];
}

function CreatePackDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<PackForm>();
  const create = useCreatePack();
  const feedback = useFeedback();
  const navigate = useNavigate();
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      const p = await create.mutateAsync({
        title: v.title,
        copyFromCurrent: v.copyFromCurrent,
        legalReferences: v.references.map((r) => ({ doc: r.doc, ...(r.issued ? { issued: r.issued.format(ISO_DATE) } : {}) })),
      });
      feedback.created();
      onClose();
      void navigate({ to: '/platform/legal-packs/$packId', params: { packId: p.id } });
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('legal.newPack')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form form={form} layout="vertical" initialValues={{ copyFromCurrent: true, references: [{ doc: '' }] }}>
        <Form.Item name="title" label={t('legal.packTitle')} rules={[{ required: true, whitespace: true }]} extra={t('legal.packTitleHint')}>
          <Input />
        </Form.Item>
        <Form.Item name="copyFromCurrent" label={t('legal.copyFromCurrent')} valuePropName="checked" extra={t('legal.copyFromCurrentHint')}>
          <Switch />
        </Form.Item>
        <Typography.Text strong>{t('legal.references')}</Typography.Text>
        <Form.List name="references" rules={[{ validator: async (_, v: unknown[]) => (v?.length ? undefined : Promise.reject(new Error(t('legal.referencesRequired')))) }]}>
          {(fields, { add, remove }, { errors }) => (
            <>
              {fields.map((f) => (
                <Space key={f.key} align="baseline" style={{ display: 'flex', marginTop: 8 }}>
                  <Form.Item name={[f.name, 'doc']} rules={[{ required: true, whitespace: true }]} style={{ marginBottom: 0 }}>
                    <Input aria-label={t('legal.referenceDoc')} placeholder={t('legal.referenceDocPlaceholder')} style={{ width: 240 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'issued']} style={{ marginBottom: 0 }}>
                    <DatePicker aria-label={t('legal.referenceIssued')} placeholder={t('legal.referenceIssued')} format={DATE_FORMAT} />
                  </Form.Item>
                  {fields.length > 1 ? <MinusCircleOutlined aria-label={t('common.remove')} onClick={() => remove(f.name)} /> : null}
                </Space>
              ))}
              <Button type="dashed" onClick={() => add({ doc: '' })} icon={<PlusOutlined />} style={{ marginTop: 8 }}>
                {t('legal.addReference')}
              </Button>
              <Form.ErrorList errors={errors} />
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

function DefinitionsTab() {
  const { t, i18n } = useTranslation(CONTENT_NS);
  const en = i18n.language.startsWith('en');
  const q = useDefinitions();
  const [filter, setFilter] = useState('');
  const [open, setOpen] = useState(false);
  const needle = filter.trim().toLowerCase();
  const rows = (q.data ?? []).filter(
    (d) => !needle || d.key.toLowerCase().includes(needle) || d.descriptionVi.toLowerCase().includes(needle) || d.descriptionEn.toLowerCase().includes(needle),
  );
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear aria-label={t('legal.searchKey')} placeholder={t('legal.searchKey')} style={{ width: 280 }} onChange={(e) => setFilter(e.target.value)} />
        <RoleGate anyOf={R.LEGAL_AUTHOR}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpen(true)}>
            {t('legal.newDefinition')}
          </Button>
        </RoleGate>
      </Space>
      <DataTable<ParamDefinition>
        rowKey="key"
        data={rows}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('legal.key'), dataIndex: 'key', render: (k: string) => <Typography.Text code>{k}</Typography.Text> },
          { title: t('legal.description'), dataIndex: 'descriptionVi', render: (_: string, d) => (en ? d.descriptionEn : d.descriptionVi) },
          { title: t('legal.domain'), dataIndex: 'domainCode' },
          {
            title: t('legal.type'),
            dataIndex: 'valueType',
            render: (v: string, d) => (
              <span>
                {t(`legal.valueType.${v}`, { defaultValue: v })}
                {d.scalarType ? ` · ${t(`legal.scalarType.${d.scalarType}`, { defaultValue: d.scalarType })}` : ''}
              </span>
            ),
          },
          { title: t('legal.unit'), dataIndex: 'unit', render: (u?: string | null) => u ?? '—' },
          {
            title: t('legal.overrideRule'),
            dataIndex: 'overrideRule',
            render: (r: string, d) => (
              <span>
                {t(`legal.rule.${r}`, { defaultValue: r })}
                {d.overrideScope ? ` · ${t(`legal.level.${d.overrideScope}`, { defaultValue: d.overrideScope })}` : ''}
              </span>
            ),
          },
        ]}
      />
      <DefinitionDrawer open={open} onClose={() => setOpen(false)} />
    </>
  );
}

function DefinitionDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t } = useTranslation(CONTENT_NS);
  const [form] = Form.useForm<NewDefinition>();
  const define = useDefine();
  const feedback = useFeedback();
  const valueType = Form.useWatch('valueType', form);
  const rule = Form.useWatch('overrideRule', form);
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await define.mutateAsync({
        ...v,
        scalarType: v.valueType === 'SCALAR' ? v.scalarType : null,
        overrideScope: v.overrideRule && v.overrideRule !== 'NONE' ? v.overrideScope : null,
      });
      feedback.created();
      form.resetFields();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={t('legal.newDefinition')} onSubmit={() => void submit()} submitting={define.isPending} error={define.error}>
      <Form form={form} layout="vertical" initialValues={{ valueType: 'SCALAR', scalarType: 'MONEY', overrideRule: 'NONE' }}>
        <Form.Item name="key" label={t('legal.key')} rules={[{ required: true, whitespace: true }]} extra={t('legal.keyHint')}>
          <Input placeholder="PIT.FAMILY_DEDUCTION.SELF" />
        </Form.Item>
        <Form.Item name="domainCode" label={t('legal.domain')} rules={[{ required: true, whitespace: true }]}>
          <Input placeholder="PIT" />
        </Form.Item>
        <Form.Item name="valueType" label={t('legal.valueTypeLabel')} rules={[{ required: true }]}>
          <Select options={VALUE_TYPES.map((v) => ({ value: v, label: t(`legal.valueType.${v}`) }))} />
        </Form.Item>
        {valueType === 'SCALAR' ? (
          <Form.Item name="scalarType" label={t('legal.scalarTypeLabel')} rules={[{ required: true }]}>
            <Select options={SCALAR_TYPES.map((v) => ({ value: v, label: t(`legal.scalarType.${v}`) }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="unit" label={t('legal.unit')}>
          <Input placeholder="VND" />
        </Form.Item>
        <Form.Item name="overrideRule" label={t('legal.overrideRule')}>
          <Select options={OVERRIDE_RULES.map((v) => ({ value: v, label: t(`legal.rule.${v}`) }))} />
        </Form.Item>
        {rule && rule !== 'NONE' ? (
          <Form.Item name="overrideScope" label={t('legal.overrideScope')} rules={[{ required: true }]}>
            <Select options={OVERRIDE_LEVELS.map((v) => ({ value: v, label: t(`legal.level.${v}`) }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="descriptionVi" label={t('legal.descriptionVi')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item name="descriptionEn" label={t('legal.descriptionEn')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

