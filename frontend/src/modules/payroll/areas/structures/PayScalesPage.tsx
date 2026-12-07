import { useState } from 'react';
import { Button, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { LegalEntityName } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { PayScale } from './api';
import { useScales } from './queries';
import { ScaleDrawer } from './forms';
import { STRUCTURES_NS } from './i18n';

/** Pay scales (thang bảng lương, US-PAY-015): steps by amount or by coefficient × a base. */
export function PayScalesPage() {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const navigate = useNavigate();
  const [creating, setCreating] = useState(false);
  const list = useScales();

  return (
    <div>
      <PageHeader
        title={ts('scale.title')}
        subTitle={ts('scale.subTitle')}
        extra={
          <PermissionGate anyOf={P.COMPENSATION_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {ts('scale.create')}
            </Button>
          </PermissionGate>
        }
      />
      <DataTable<PayScale>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: ts('scale.empty') }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, r) => (
              <Link to="/payroll/pay-scales/$scaleId" params={{ scaleId: r.id }}>
                <code>{code}</code>
              </Link>
            ),
          },
          { title: t('field.name'), dataIndex: 'name' },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => (id ? <LegalEntityName id={id} /> : ts('scale.allEntities')) },
          { title: ts('scale.type'), dataIndex: 'scaleType', render: (v: string) => <Tag>{ts(`scale.typeName.${v}`)}</Tag> },
          {
            title: ts('scale.base'),
            key: 'base',
            render: (_, r) => (r.scaleType === 'COEFFICIENT' ? (r.baseParamKey ? <code>{r.baseParamKey}</code> : formatMoney(r.baseAmount)) : null),
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
        ]}
      />
      {creating ? (
        <ScaleDrawer onClose={() => setCreating(false)} onSaved={(s) => void navigate({ to: '/payroll/pay-scales/$scaleId', params: { scaleId: s.id } })} />
      ) : null}
    </div>
  );
}
