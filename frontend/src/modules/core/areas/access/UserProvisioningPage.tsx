import { useMemo, useState } from 'react';
import { Tabs } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, StatusTag } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import {
  PROVISIONING_KINDS,
  USER_STATUSES,
  type EmploymentLinkStatus,
  type PlannedAccount,
  type ProvisioningKind,
  type UserStatus,
} from './api';
import { useUserProvisioning } from './queries';
import './i18n';

const LINK_STATUSES: EmploymentLinkStatus[] = ['PREVIEW', 'ACTIVE', 'ENDED', 'CANCELLED'];

/**
 * Accounts Core prepares from People events (BR-CORE-030, P-04): users created before their hire date, planned access
 * revocations of leavers, and recent changes. Read-only; needs core.user.view for the whole tenant.
 */
export function UserProvisioningPage() {
  const { t } = useTranslation();
  const { t: ta } = useTranslation('core-access');
  const [kind, setKind] = useState<ProvisioningKind>('UPCOMING');
  const query = useUserProvisioning(kind);
  const userStatusLabels = useMemo(
    () => Object.fromEntries(USER_STATUSES.map((s) => [s, ta(`users.status.${s}`)])),
    [ta],
  );
  const linkLabels = useMemo(
    () => Object.fromEntries(LINK_STATUSES.map((s) => [s, ta(`provisioning.linkStatus.${s}`)])),
    [ta],
  );

  return (
    <div>
      <PageHeader title={ta('provisioning.title')} subTitle={ta('provisioning.intro')} />
      <Tabs
        activeKey={kind}
        onChange={(k) => setKind(k as ProvisioningKind)}
        items={PROVISIONING_KINDS.map((k) => ({ key: k, label: ta(`provisioning.kind.${k}`) }))}
      />
      <DataTable<PlannedAccount>
        rowKey={(r) => `${r.userAccountId}:${r.employmentId}`}
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: ta(`provisioning.empty.${kind}`) }}
        columns={[
          {
            title: ta('users.login'),
            dataIndex: 'login',
            render: (login: string, row) => (
              <Link to="/core/users/$userId" params={{ userId: row.userAccountId }}>
                {login}
              </Link>
            ),
          },
          { title: ta('users.displayName'), dataIndex: 'displayName', render: (v: string | null) => v ?? '—' },
          { title: ta('provisioning.legalEntity'), dataIndex: 'legalEntityCode' },
          {
            title: ta('provisioning.hireDate'),
            dataIndex: 'hireDate',
            render: (v: string | null) => formatDate(v),
          },
          {
            title: ta('provisioning.revocationAt'),
            dataIndex: 'accessRevocationAt',
            render: (v: string | null) => (v ? formatDateTime(v) : '—'),
          },
          {
            title: ta('provisioning.link'),
            dataIndex: 'linkStatus',
            render: (s: EmploymentLinkStatus) => <StatusTag status={s} labels={linkLabels} />,
          },
          {
            title: t('field.status'),
            dataIndex: 'userStatus',
            render: (s: UserStatus) => <StatusTag status={s} labels={userStatusLabels} />,
          },
        ]}
      />
    </div>
  );
}
