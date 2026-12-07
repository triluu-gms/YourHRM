import { useState } from 'react';
import { Button, Select, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { PAY_NS, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { Structure } from './api';
import { useStructures } from './queries';
import { StructureDrawer } from './forms';
import { CriteriaSummary } from './components';
import { ResolveCard } from './ResolveCard';
import { STRUCTURES_NS } from './i18n';

/** Salary structures (BR-PAY-007, US-PAY-014): criteria → lines of pay components with defaults. */
export function StructuresPage() {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const navigate = useNavigate();
  const [status, setStatus] = useState<string | undefined>();
  const [creating, setCreating] = useState(false);
  const list = useStructures(status);
  const rows = [...(list.data ?? [])].sort((a, b) => a.priority - b.priority || a.code.localeCompare(b.code));

  return (
    <div>
      <PageHeader
        title={ts('structure.title')}
        subTitle={ts('structure.subTitle')}
        extra={
          <PermissionGate anyOf={P.COMPENSATION_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {ts('structure.create')}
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
            options={(['DRAFT', 'ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      <DataTable<Structure>
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: ts('structure.empty') }}
        columns={[
          { title: ts('field.priority'), dataIndex: 'priority', width: 90, align: 'right' },
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, r) => (
              <Link to="/payroll/salary-structures/$structureId" params={{ structureId: r.id }}>
                <code>{code}</code>
              </Link>
            ),
          },
          { title: t('field.name'), dataIndex: 'name' },
          { title: ts('structure.criteria'), key: 'criteria', render: (_, r) => <CriteriaSummary criteria={r.criteria} /> },
          { title: ts('line.count'), key: 'lines', align: 'right', render: (_, r) => r.lines.length },
          { title: tp('common.validity'), key: 'validity', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
        ]}
      />
      <ResolveCard />
      {creating ? (
        <StructureDrawer
          onClose={() => setCreating(false)}
          onSaved={(s) => void navigate({ to: '/payroll/salary-structures/$structureId', params: { structureId: s.id } })}
        />
      ) : null}
    </div>
  );
}
