import { useState } from 'react';
import { Button, Input, Modal, Select, Space, Tag, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { Flag, useName } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { COMPONENT_TYPES, type PayComponent, type PresetResult } from './api';
import { useComponents, useCreatePresets } from './queries';
import { ComponentDrawer } from './ComponentForms';
import { TypeTag } from './components';
import { COMPONENTS_NS } from './i18n';

/** The pay component catalogue (BR-PAY-001/002/004/012; US-PAY-009/010/011). */
export function ComponentsPage() {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const name = useName();
  const navigate = useNavigate();
  const fb = useFeedback();
  const [type, setType] = useState<string | undefined>();
  const [status, setStatus] = useState<string | undefined>('ACTIVE');
  const [search, setSearch] = useState('');
  const [creating, setCreating] = useState(false);
  const [presetResult, setPresetResult] = useState<PresetResult | null>(null);
  const list = useComponents(type, status);
  const presets = useCreatePresets();

  const q = search.trim().toLowerCase();
  const rows = (list.data ?? []).filter(
    (c) => !q || c.code.toLowerCase().includes(q) || name(c).toLowerCase().includes(q),
  );

  const runPresets = async () => {
    try {
      setPresetResult(await presets.mutateAsync({}));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={tc('list.title')}
        subTitle={tc('list.subTitle')}
        extra={
          <PermissionGate anyOf={P.COMPONENT_UPDATE}>
            <Space>
              <ConfirmButton
                loading={presets.isPending}
                title={tc('preset.confirm')}
                description={tc('preset.confirmHint')}
                onConfirm={runPresets}
              >
                {tc('preset.button')}
              </ConfirmButton>
              <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
                {tc('component.create')}
              </Button>
            </Space>
          </PermissionGate>
        }
      >
        <Space wrap>
          <Input.Search
            allowClear
            aria-label={t('action.search')}
            placeholder={tc('list.search')}
            onSearch={setSearch}
            onChange={(e) => !e.target.value && setSearch('')}
            style={{ width: 240 }}
          />
          <Select
            aria-label={tc('field.type')}
            allowClear
            placeholder={tc('field.type')}
            style={{ width: 200 }}
            value={type}
            onChange={setType}
            options={COMPONENT_TYPES.map((x) => ({ value: x, label: tc(`type.${x}`) }))}
          />
          <Select
            aria-label={t('field.status')}
            allowClear
            placeholder={t('field.status')}
            style={{ width: 160 }}
            value={status}
            onChange={setStatus}
            options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      <DataTable<PayComponent>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tc('list.empty') }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, r) => (
              <Link to="/payroll/components/$componentId" params={{ componentId: r.id }}>
                <code>{code}</code>
              </Link>
            ),
          },
          { title: t('field.name'), key: 'name', render: (_, r) => name(r) },
          { title: tc('field.type'), dataIndex: 'type', render: (v: PayComponent['type']) => <TypeTag type={v} /> },
          { title: tc('field.contractAllowanceShort'), dataIndex: 'contractAllowance', render: (v: boolean) => <Flag on={v} /> },
          {
            title: tc('field.system'),
            dataIndex: 'system',
            render: (v: boolean) => (v ? <Tag>{tc('field.systemTag')}</Tag> : null),
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
        ]}
      />
      {creating ? (
        <ComponentDrawer
          onClose={() => setCreating(false)}
          onSaved={(c) => void navigate({ to: '/payroll/components/$componentId', params: { componentId: c.id } })}
        />
      ) : null}
      <Modal
        open={!!presetResult}
        title={tc('preset.resultTitle')}
        onCancel={() => setPresetResult(null)}
        footer={<Button onClick={() => setPresetResult(null)}>{t('action.close')}</Button>}
      >
        {presetResult ? <PresetSummary result={presetResult} /> : null}
      </Modal>
    </div>
  );
}

function PresetSummary({ result }: { result: PresetResult }) {
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const line = (label: string, codes: string[]) =>
    codes.length > 0 ? (
      <Typography.Paragraph>
        <strong>{label}:</strong> {codes.map((c) => <Tag key={c}>{c}</Tag>)}
      </Typography.Paragraph>
    ) : null;
  return (
    <div>
      {line(tc('preset.created'), result.created)}
      {line(tc('preset.completed'), result.completed)}
      {line(tc('preset.existing'), result.existing)}
      {result.incomplete.length > 0 ? (
        <Typography.Paragraph>
          <strong>{tc('preset.incomplete')}:</strong>
          <ul>
            {result.incomplete.map((i) => (
              <li key={i.code}>
                <code>{i.code}</code> – {i.reason}
              </li>
            ))}
          </ul>
        </Typography.Paragraph>
      ) : null}
      {result.warnings.map((w) => (
        <Typography.Paragraph key={w} type="warning">
          {w}
        </Typography.Paragraph>
      ))}
    </div>
  );
}
