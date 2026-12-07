import { useState } from 'react';
import { Button, Input, Select, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { PayrollPermissions as P } from '../../permissions';
import type { Formula } from './api';
import { useFormulas } from './queries';
import { FormulaDrawer } from './forms';
import { FORMULAS_NS } from './i18n';

/** YFL formulas of the tenant (BR-PAY-003, ADR-0008, US-PAY-007). */
export function FormulasPage() {
  const { t } = useTranslation();
  const { t: tf } = useTranslation(FORMULAS_NS);
  const navigate = useNavigate();
  const [status, setStatus] = useState<string | undefined>('ACTIVE');
  const [search, setSearch] = useState('');
  const [creating, setCreating] = useState(false);
  const list = useFormulas(status);
  const q = search.trim().toLowerCase();
  const rows = (list.data ?? []).filter((f) => !q || f.code.toLowerCase().includes(q) || f.name.toLowerCase().includes(q));

  return (
    <div>
      <PageHeader
        title={tf('formula.title')}
        subTitle={tf('formula.subTitle')}
        extra={
          <PermissionGate anyOf={P.FORMULA_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {tf('formula.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <Input.Search
            allowClear
            aria-label={t('action.search')}
            placeholder={tf('formula.search')}
            onSearch={setSearch}
            onChange={(e) => !e.target.value && setSearch('')}
            style={{ width: 240 }}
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
      <DataTable<Formula>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tf('formula.empty') }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, r) => (
              <Link to="/payroll/formulas/$formulaId" params={{ formulaId: r.id }}>
                <code>{code}</code>
              </Link>
            ),
          },
          { title: t('field.name'), dataIndex: 'name' },
          { title: tf('field.resultType'), dataIndex: 'resultType', render: (v: string) => tf(`resultType.${v}`, { defaultValue: v }) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
        ]}
      />
      {creating ? (
        <FormulaDrawer
          onClose={() => setCreating(false)}
          onSaved={(f) => void navigate({ to: '/payroll/formulas/$formulaId', params: { formulaId: f.id } })}
        />
      ) : null}
    </div>
  );
}
