import { useState } from 'react';
import { Button, Space, Table, Typography } from 'antd';
import { EditOutlined, UnorderedListOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { Flag, PAY_NS, usePayFormulas, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { StructureLine } from './api';
import { useStructure, useStructureStatus } from './queries';
import { LinesDrawer, StructureDrawer } from './forms';
import { CriteriaSummary } from './components';
import { STRUCTURES_NS } from './i18n';

/** One salary structure: its criteria and lines; activate once it has lines. */
export function StructureDetailPage({ structureId }: { structureId: UUID }) {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const query = useStructure(structureId);
  const formulas = usePayFormulas();
  const setStatus = useStructureStatus(structureId);
  const [editing, setEditing] = useState(false);
  const [editingLines, setEditingLines] = useState(false);
  const s = query.data;

  const change = async (status: 'ACTIVE' | 'INACTIVE') => {
    if (!s) return;
    try {
      await setStatus.mutateAsync({ status, version: s.version });
      fb.saved();
    } catch (e) {
      fb.failed(e);
    }
  };

  const formulaCode = (id?: string | null) => (id ? (formulas.data?.find((f) => f.id === id)?.code ?? '—') : null);

  return (
    <div>
      <PageHeader
        title={s ? `${s.code} – ${s.name}` : ts('structure.title')}
        breadcrumb={[{ label: ts('structure.title'), to: '/payroll/salary-structures' }, { label: s?.code ?? '…' }]}
        extra={
          s ? (
            <PermissionGate anyOf={P.COMPENSATION_UPDATE}>
              <Space>
                <Button icon={<EditOutlined />} onClick={() => setEditing(true)}>
                  {t('action.edit')}
                </Button>
                <Button icon={<UnorderedListOutlined />} onClick={() => setEditingLines(true)}>
                  {ts('line.edit')}
                </Button>
                {s.status === 'ACTIVE' ? (
                  <ConfirmButton danger title={ts('structure.deactivateConfirm')} onConfirm={() => change('INACTIVE')}>
                    {t('action.deactivate')}
                  </ConfirmButton>
                ) : (
                  <ConfirmButton type="primary" disabled={s.lines.length === 0} title={ts('structure.activateConfirm')} onConfirm={() => change('ACTIVE')}>
                    {t('action.activate')}
                  </ConfirmButton>
                )}
              </Space>
            </PermissionGate>
          ) : null
        }
      />
      {query.error ? <ProblemAlert error={query.error} /> : null}
      {s ? (
        <>
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('field.code'), value: <code>{s.code}</code> },
              { label: t('field.name'), value: s.name },
              { label: ts('field.priority'), value: s.priority },
              { label: tp('common.validity'), value: <Validity from={s.validFrom} to={s.validTo} /> },
              { label: ts('structure.criteria'), value: <CriteriaSummary criteria={s.criteria} />, span: 2 },
              { label: t('field.status'), value: <StatusTag status={s.status} /> },
            ]}
          />
          <Typography.Title level={5}>{ts('line.heading')}</Typography.Title>
          <Table<StructureLine>
            size="small"
            rowKey="id"
            pagination={false}
            locale={{ emptyText: ts('line.empty') }}
            dataSource={[...s.lines].sort((a, b) => a.calcOrder - b.calcOrder)}
            columns={[
              { title: ts('line.calcOrder'), dataIndex: 'calcOrder', width: 90, align: 'right' },
              { title: ts('line.component'), key: 'c', render: (_, l) => <span><code>{l.componentCode}</code> – {l.componentName}</span> },
              { title: ts('line.defaultAmount'), dataIndex: 'defaultAmount', align: 'right', render: (v?: number | null) => (v != null ? formatMoney(v) : null) },
              { title: ts('line.formula'), dataIndex: 'formulaId', render: (id?: string | null) => (id ? <code>{formulaCode(id)}</code> : null) },
              { title: ts('line.mandatory'), dataIndex: 'mandatory', render: (v: boolean) => <Flag on={v} /> },
            ]}
          />
          {editing ? <StructureDrawer structure={s} onClose={() => setEditing(false)} /> : null}
          {editingLines ? <LinesDrawer structure={s} onClose={() => setEditingLines(false)} /> : null}
        </>
      ) : null}
    </div>
  );
}
