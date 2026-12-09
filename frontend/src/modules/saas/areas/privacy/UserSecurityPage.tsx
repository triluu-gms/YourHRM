import { useState } from 'react';
import { Input, Select, Space } from 'antd';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, PageHeader, StatusTag, useFeedback, usePaging } from '@/shared/components';
import { SaasPermissions as P } from '../../permissions';
import type { UserLookup } from './api';
import { useForceLogout, useLogoutAll, useResetMfa, useUsers } from './queries';
import { useStepUp } from './components';
import { PRIVACY_NS } from './i18n';

const USER_STATUSES = ['INVITED', 'ACTIVE', 'FORMER_EMPLOYEE', 'DEACTIVATED', 'LOCKED'];

/** Sign-in sessions and MFA of users: forced logout of one user or of the whole tenant, MFA reset with step-up (US-SAAS-023/025). */
export function UserSecurityPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const stepUp = useStepUp();
  const paging = usePaging();
  const [q, setQ] = useState('');
  const [status, setStatus] = useState<string | undefined>();
  const users = useUsers({ q: q || undefined, status, page: paging.page, size: paging.size });
  const logout = useForceLogout();
  const logoutAll = useLogoutAll();
  const resetMfa = useResetMfa();

  const doLogout = async (u: UserLookup) => {
    try {
      const r = await logout.mutateAsync(u.id);
      feedback.done(t('users.loggedOut', { count: r.sessionsEnded }));
    } catch (e) {
      feedback.failed(e);
    }
  };
  const doLogoutAll = async () => {
    try {
      const r = await logoutAll.mutateAsync();
      feedback.done(t('users.tenantLoggedOut', { count: r.usersLoggedOut }));
    } catch (e) {
      feedback.failed(e);
    }
  };
  const doReset = async (u: UserLookup) => {
    try {
      await resetMfa.mutateAsync(u.id);
      feedback.done(t('users.mfaReset'));
    } catch (e) {
      if (!stepUp(e)) feedback.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('users.title')}
        subTitle={t('users.subTitle')}
        extra={
          <PermissionGate anyOf={P.USER_SESSION_REVOKE}>
            <ConfirmButton danger loading={logoutAll.isPending} title={t('users.logoutAllConfirm')} description={t('users.logoutAllHint')} onConfirm={doLogoutAll}>
              {t('users.logoutAll')}
            </ConfirmButton>
          </PermissionGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search
          allowClear
          aria-label={t('common.searchUser')}
          placeholder={t('common.searchUser')}
          style={{ width: 280 }}
          onSearch={(v) => {
            setQ(v);
            paging.reset();
          }}
        />
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 200 }}
          value={status}
          onChange={(s) => {
            setStatus(s);
            paging.reset();
          }}
          options={USER_STATUSES.map((s) => ({ value: s, label: t(`userStatus.${s}`) }))}
        />
      </Space>
      <DataTable<UserLookup>
        data={users.data ? { items: users.data.items, page: users.data.page ?? paging.page, size: users.data.size ?? paging.size, total: users.data.total ?? users.data.items.length } : undefined}
        isLoading={users.isLoading}
        error={users.error}
        paging={paging}
        columns={[
          { title: t('users.login'), dataIndex: 'login' },
          { title: t('users.name'), dataIndex: 'displayName', render: (n?: string | null) => n ?? '—' },
          { title: t('users.email'), dataIndex: 'email', render: (n?: string | null) => n ?? '—' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`userStatus.${s}`) }} /> },
          {
            key: 'actions',
            render: (_, u) => (
              <Space>
                <PermissionGate anyOf={P.USER_SESSION_REVOKE}>
                  <ConfirmButton size="small" title={t('users.logoutConfirm', { user: u.displayName ?? u.login })} onConfirm={() => doLogout(u)}>
                    {t('users.logout')}
                  </ConfirmButton>
                </PermissionGate>
                <PermissionGate anyOf={P.USER_MFA_RESET}>
                  <ConfirmButton size="small" danger title={t('users.mfaResetConfirm', { user: u.displayName ?? u.login })} description={t('users.mfaResetHint')} onConfirm={() => doReset(u)}>
                    {t('users.resetMfa')}
                  </ConfirmButton>
                </PermissionGate>
              </Space>
            ),
          },
        ]}
      />
    </div>
  );
}
