import { useState } from 'react';
import { Button, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { useName } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { LookupTable } from './api';
import { useLookupTables } from './queries';
import { LookupTableDrawer } from './LookupTableForms';
import { FORMULAS_NS } from './i18n';

/** Lookup tables read by formulas through `LOOKUP` (KEYED) and `BRACKET` (BANDS). */
export function LookupTablesPage() {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const name = useName();
  const navigate = useNavigate();
  const [status, setStatus] = useState<string | undefined>('ACTIVE');
  const [creating, setCreating] = useState(false);
  const list = useLookupTables(status);

  return (
    <div>
      <PageHeader
        title={tf('table.title')}
        subTitle={tf('table.subTitle')}
        extra={
          <PermissionGate anyOf={P.FORMULA_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {tf('table.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space>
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
      <DataTable<LookupTable>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tf('table.empty') }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, r) => (
              <Link to="/payroll/lookup-tables/$tableId" params={{ tableId: r.id }}>
                <code>{code}</code>
              </Link>
            ),
          },
          { title: t('field.name'), key: 'name', render: (_, r) => name(r) },
          { title: tf('table.kind'), dataIndex: 'kind', render: (k: string) => <Tag>{tf(`table.kindName.${k}`, { defaultValue: k })}</Tag> },
          {
            title: tf('table.signature'),
            key: 'sig',
            render: (_, r) =>
              r.kind === 'BANDS' ? tf('table.bandsSignature') : `${r.keyTypes.map((k) => tf(`resultType.${k}`)).join(', ')} → ${tf(`resultType.${r.valueType}`)}`,
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
        ]}
      />
      {creating ? (
        <LookupTableDrawer
          onClose={() => setCreating(false)}
          onSaved={(tb) => void navigate({ to: '/payroll/lookup-tables/$tableId', params: { tableId: tb.id } })}
        />
      ) : null}
    </div>
  );
}
