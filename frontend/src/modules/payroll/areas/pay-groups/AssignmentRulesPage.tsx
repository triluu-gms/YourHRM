import { useState } from 'react';
import { Button, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { LegalEntityName, LegalEntitySelect, LocationName, PAY_NS, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { AssignmentRule } from './api';
import { useRules } from './queries';
import { PayGroupSelect, RuleDrawer } from './forms';
import { GROUPS_NS } from './i18n';

/** Pay-group assignment rules (BR-PAY-085, US-PAY-021): category / location → pay group, lowest priority wins. */
export function AssignmentRulesPage() {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const canUpdate = usePermission(P.PAYGROUP_UPDATE);
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [payGroupId, setPayGroupId] = useState<UUID | undefined>();
  const [editing, setEditing] = useState<AssignmentRule | 'new' | null>(null);
  const rules = useRules(legalEntityId, payGroupId);
  const rows = [...(rules.data ?? [])].sort((a, b) => a.priority - b.priority || a.validFrom.localeCompare(b.validFrom));

  return (
    <div>
      <PageHeader
        title={tg('rule.title')}
        subTitle={tg('rule.subTitle')}
        extra={
          <PermissionGate anyOf={P.PAYGROUP_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
              {tg('rule.create')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect
            aria-label={t('field.legalEntity')}
            placeholder={t('field.legalEntity')}
            style={{ width: 280 }}
            value={legalEntityId}
            onChange={(v) => {
              setLegalEntityId(v);
              setPayGroupId(undefined);
            }}
          />
          <PayGroupSelect legalEntityId={legalEntityId} allowClear placeholder={tg('field.payGroup')} style={{ width: 240 }} value={payGroupId} onChange={setPayGroupId} />
        </Space>
      </PageHeader>
      <DataTable<AssignmentRule>
        data={rows}
        isLoading={rules.isLoading}
        error={rules.error}
        locale={{ emptyText: tg('rule.empty') }}
        columns={[
          { title: tg('field.priority'), dataIndex: 'priority', width: 90, align: 'right' },
          { title: tg('field.payGroup'), dataIndex: 'payGroupCode', render: (c: string) => <code>{c}</code> },
          { title: t('field.legalEntity'), dataIndex: 'legalEntityId', render: (id: UUID) => <LegalEntityName id={id} /> },
          { title: tg('field.employeeCategory'), dataIndex: 'employeeCategoryCode', render: (c?: string | null) => c ?? tg('rule.any') },
          { title: tg('field.workerCategory'), dataIndex: 'workerCategoryCode', render: (c?: string | null) => c ?? tg('rule.any') },
          { title: t('field.location'), dataIndex: 'locationId', render: (id?: UUID | null) => (id ? <LocationName id={id} /> : tg('rule.any')) },
          { title: tp('common.validity'), key: 'validity', render: (_, r) => <Validity from={r.validFrom} to={r.validTo} /> },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} /> },
          ...(canUpdate
            ? [
                {
                  title: t('field.actions'),
                  key: 'actions',
                  render: (_: unknown, r: AssignmentRule) => (
                    <Button size="small" onClick={() => setEditing(r)}>
                      {t('action.edit')}
                    </Button>
                  ),
                },
              ]
            : []),
        ]}
      />
      {editing ? <RuleDrawer rule={editing === 'new' ? undefined : editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}
