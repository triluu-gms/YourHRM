import { useState } from 'react';
import { Button, Select, Space, Tag } from 'antd';
import { LockOutlined, PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { LegalEntityName, LegalEntitySelect, useName } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { PayGroup } from './api';
import { usePayGroups } from './queries';
import { PayGroupDrawer } from './forms';
import { StdDayLabel } from './components';
import { GROUPS_NS } from './i18n';

/** Pay groups (BR-PAY-008/009/081): one legal entity each, a pay cycle, deadlines and a standard-day method. */
export function PayGroupsPage() {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const name = useName();
  const navigate = useNavigate();
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>('ACTIVE');
  const [creating, setCreating] = useState(false);
  const list = usePayGroups(legalEntityId, status);

  return (
    <div>
      <PageHeader
        title={tg('group.title')}
        subTitle={tg('group.subTitle')}
        extra={
          <PermissionGate anyOf={P.PAYGROUP_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {tg('group.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 280 }} value={legalEntityId} onChange={setLegalEntityId} />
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
      <DataTable<PayGroup>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: tg('group.empty') }}
        columns={[
          {
            title: t('field.code'),
            dataIndex: 'code',
            render: (code: string, r) => (
              <Space size={4}>
                <Link to="/payroll/pay-groups/$payGroupId" params={{ payGroupId: r.id }}>
                  <code>{code}</code>
                </Link>
                {r.confidential ? <LockOutlined title={tg('field.confidential')} aria-label={tg('field.confidential')} /> : null}
              </Space>
            ),
          },
          { title: t('field.name'), key: 'name', render: (_, r) => name(r) },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          {
            title: tg('field.period'),
            key: 'period',
            render: (_, r) => (r.periodStartDay === 1 ? tg('group.calendarMonth') : tg('group.periodFrom', { day: r.periodStartDay })),
          },
          {
            title: tg('field.payDay'),
            key: 'payDay',
            render: (_, r) => tg(r.payDayMonthOffset === 1 ? 'group.payDayNext' : 'group.payDaySame', { day: r.payDay }),
          },
          { title: tg('field.stdDayMethod'), key: 'std', render: (_, r) => <StdDayLabel method={r.stdDayMethod} value={r.stdDayValue} /> },
          { title: t('field.status'), dataIndex: 'status', render: (s: string, r) => (
            <Space size={4}>
              <StatusTag status={s} />
              {r.structureLocked ? <Tag>{tg('group.inUse')}</Tag> : null}
            </Space>
          ) },
        ]}
      />
      {creating ? (
        <PayGroupDrawer onClose={() => setCreating(false)} onSaved={(g) => void navigate({ to: '/payroll/pay-groups/$payGroupId', params: { payGroupId: g.id } })} />
      ) : null}
    </div>
  );
}
