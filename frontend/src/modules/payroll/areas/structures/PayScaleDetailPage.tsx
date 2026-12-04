import { useState } from 'react';
import { Button, Checkbox, Space } from 'antd';
import { EditOutlined, PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { AsOfPicker, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag } from '@/shared/components';
import { formatMoney, today } from '@/shared/format';
import { GradeName, LegalEntityName, PAY_NS, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { ScaleStep } from './api';
import { useScale, useSteps } from './queries';
import { ScaleDrawer, StepDrawer } from './forms';
import { STRUCTURES_NS } from './i18n';

/** One pay scale and its effective-dated steps. */
export function PayScaleDetailPage({ scaleId }: { scaleId: UUID }) {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const query = useScale(scaleId);
  const [asOf, setAsOf] = useState(today());
  const [all, setAll] = useState(false);
  const steps = useSteps(scaleId, all ? undefined : asOf);
  const [editing, setEditing] = useState(false);
  const [adding, setAdding] = useState(false);
  const s = query.data;
  const rows = [...(steps.data ?? [])].sort((a, b) => a.stepNo - b.stepNo || b.validFrom.localeCompare(a.validFrom));
  const nextNo = Math.max(0, ...rows.map((r) => r.stepNo)) + 1;

  return (
    <div>
      <PageHeader
        title={s ? `${s.code} – ${s.name}` : ts('scale.title')}
        breadcrumb={[{ label: ts('scale.title'), to: '/payroll/pay-scales' }, { label: s?.code ?? '…' }]}
        extra={
          s ? (
            <PermissionGate anyOf={P.COMPENSATION_UPDATE}>
              <Space>
                <Button icon={<EditOutlined />} onClick={() => setEditing(true)}>
                  {t('action.edit')}
                </Button>
                <Button type="primary" icon={<PlusOutlined />} onClick={() => setAdding(true)}>
                  {ts('step.add')}
                </Button>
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
              { label: t('field.legalEntity'), value: s.legalEntityId ? <LegalEntityName id={s.legalEntityId} /> : ts('scale.allEntities') },
              { label: ts('scale.type'), value: ts(`scale.typeName.${s.scaleType}`) },
              { label: ts('scale.baseParamKey'), value: s.baseParamKey ? <code>{s.baseParamKey}</code> : null, hideEmpty: true },
              { label: ts('scale.baseAmount'), value: s.baseAmount != null ? formatMoney(s.baseAmount) : null, hideEmpty: true },
              { label: ts('scale.registeredRef'), value: s.registeredRef, hideEmpty: true },
              { label: t('field.status'), value: <StatusTag status={s.status} /> },
            ]}
          />
          <Space style={{ marginBottom: 12 }}>
            <AsOfPicker value={asOf} onChange={setAsOf} label={tp('common.asOf')} />
            <Checkbox checked={all} onChange={(e) => setAll(e.target.checked)}>
              {ts('step.allDates')}
            </Checkbox>
          </Space>
          <DataTable<ScaleStep>
            data={rows}
            isLoading={steps.isLoading}
            error={steps.error}
            locale={{ emptyText: ts('step.empty') }}
            columns={[
              { title: ts('step.no'), dataIndex: 'stepNo', width: 80, align: 'right' },
              { title: ts('step.code'), dataIndex: 'stepCode', render: (c: string) => <code>{c}</code> },
              { title: ts('field.grade'), dataIndex: 'gradeId', render: (id?: UUID | null) => (id ? <GradeName id={id} /> : null) },
              ...(s.scaleType === 'COEFFICIENT'
                ? [{ title: ts('step.coefficient'), dataIndex: 'coefficient', align: 'right' as const }]
                : [{ title: ts('step.amount'), dataIndex: 'amount', align: 'right' as const, render: (v?: number | null) => formatMoney(v) }]),
              { title: ts('step.monthsToNextStep'), dataIndex: 'monthsToNextStep', align: 'right' },
              { title: tp('common.validity'), key: 'validity', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
            ]}
          />
          {editing ? <ScaleDrawer scale={s} onClose={() => setEditing(false)} /> : null}
          {adding ? <StepDrawer scale={s} nextNo={nextNo} onClose={() => setAdding(false)} /> : null}
        </>
      ) : null}
    </div>
  );
}
