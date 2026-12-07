import { useState } from 'react';
import { Button, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, EmployeeName, PageHeader } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { LegalEntityName, LegalEntitySelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { SETTLEMENT_STATUSES, type Settlement } from './api';
import { useSettlements } from './queries';
import { money, SettlementStatusTag } from './components';
import { OpenSettlementDrawer } from './forms';
import { SETTLEMENT_NS } from './i18n';

/** Final settlements on termination (quyết toán nghỉ việc, US-PAY-087): deadline, status, amount. */
export function SettlementsPage() {
  const { t: tc } = useTranslation();
  const { t } = useTranslation(SETTLEMENT_NS);
  const navigate = useNavigate();
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [status, setStatus] = useState<string | undefined>();
  const [opening, setOpening] = useState(false);
  const list = useSettlements({ legalEntityId, status });
  const rows = [...(list.data ?? [])].sort((a, b) => b.terminationDate.localeCompare(a.terminationDate));

  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          <PermissionGate anyOf={P.SETTLEMENT_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setOpening(true)}>
              {t('open.button')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 260 }} value={legalEntityId} onChange={setLegalEntityId} />
          <Select
            aria-label={tc('field.status')}
            placeholder={tc('field.status')}
            allowClear
            style={{ width: 180 }}
            value={status}
            onChange={setStatus}
            options={SETTLEMENT_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
          />
        </Space>
      </PageHeader>
      <DataTable<Settlement>
        rowKey="id"
        data={rows}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('empty') }}
        columns={[
          {
            title: t('field.employeeNo'),
            key: 'emp',
            render: (_, s) => (
              <Link to="/payroll/final-settlements/$settlementId" params={{ settlementId: s.id }}>
                {s.employeeNo ?? <EmployeeName id={s.employmentId} />}
              </Link>
            ),
          },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          { title: t('field.terminationDate'), dataIndex: 'terminationDate', render: formatDate },
          {
            title: t('field.deadline'),
            key: 'deadline',
            render: (_, s) => (
              <>
                {s.deadlineDate ? formatDate(s.deadlineDate) : null}
                {s.overdue ? <Tag color="red" style={{ marginLeft: 6 }}>{t('overdue')}</Tag> : null}
              </>
            ),
          },
          { title: t('field.severance'), dataIndex: 'severanceAmount', align: 'right', render: money },
          { title: tc('field.status'), dataIndex: 'status', render: (s: string) => <SettlementStatusTag status={s} /> },
        ]}
      />
      {opening ? (
        <OpenSettlementDrawer
          onClose={() => setOpening(false)}
          onOpened={(s) => void navigate({ to: '/payroll/final-settlements/$settlementId', params: { settlementId: s.id } })}
        />
      ) : null}
    </div>
  );
}
