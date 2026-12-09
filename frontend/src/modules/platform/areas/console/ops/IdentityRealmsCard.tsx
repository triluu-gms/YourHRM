import { Alert, Card, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable } from '@/shared/components';
import { CONSOLE_NS } from '../i18n';
import type { RealmSyncStatus } from '../api';
import { useIdentityRealms, useSyncIdentityRealms } from '../queries';
import { ConsoleProblem } from '../common';

const COLOURS: Record<string, string> = {
  UP_TO_DATE: 'green',
  SYNCED: 'green',
  OUTDATED: 'gold',
  BUSY: 'blue',
  MISSING: 'red',
  FAILED: 'red',
  UNREADABLE: 'red',
};

const short = (fp?: string | null) => (fp ? fp.slice(0, 12) : '—');

/**
 * The own identity realms of the DEDICATED tenants against the shared realm (SP-8 decision c): status of each realm,
 * sync of the outdated ones (as the nightly job does) and a forced rebuild of one realm. PLATFORM_OPS only (the page
 * is gated).
 */
export function IdentityRealmsCard() {
  const { t } = useTranslation(CONSOLE_NS);
  const realms = useIdentityRealms();
  const sync = useSyncIdentityRealms();
  const last = sync.data;
  return (
    <Card
      size="small"
      title={t('identityRealms.title')}
      style={{ marginTop: 16 }}
      extra={
        <ConfirmButton
          loading={sync.isPending && !sync.variables?.tenantId}
          title={t('identityRealms.confirmAll')}
          onConfirm={() => sync.mutate({})}
        >
          {t('identityRealms.syncAll')}
        </ConfirmButton>
      }
    >
      <Typography.Paragraph type="secondary">{t('identityRealms.hint')}</Typography.Paragraph>
      <ConsoleProblem error={realms.error ?? sync.error} style={{ marginBottom: 12 }} />
      {last ? (
        <Alert
          showIcon
          style={{ marginBottom: 12 }}
          type={last.realms.some((r) => r.status === 'FAILED') ? 'warning' : 'success'}
          message={t('identityRealms.result', {
            synced: last.realms.filter((r) => r.status === 'SYNCED').length,
            failed: last.realms.filter((r) => r.status === 'FAILED').length,
          })}
        />
      ) : null}
      {realms.data ? (
        <Space style={{ marginBottom: 12 }}>
          <Typography.Text type="secondary">{t('identityRealms.template')}</Typography.Text>
          <Typography.Text code>{short(realms.data.templateFingerprint)}</Typography.Text>
        </Space>
      ) : null}
      <DataTable<RealmSyncStatus>
        rowKey="realm"
        isLoading={realms.isLoading}
        data={realms.data?.realms ?? []}
        columns={[
          { title: t('identityRealms.tenant'), dataIndex: 'slug' },
          { title: t('identityRealms.realm'), dataIndex: 'realm', render: (r: string) => <Typography.Text code>{r}</Typography.Text> },
          {
            title: t('identityRealms.status'),
            dataIndex: 'status',
            render: (s: string) => <Tag color={COLOURS[s] ?? 'default'}>{t(`identityRealms.state.${s}`, { defaultValue: s })}</Tag>,
          },
          {
            title: t('identityRealms.signIn'),
            dataIndex: 'enabled',
            render: (e?: boolean | null) =>
              e == null ? '' : <Tag color={e ? 'green' : 'red'}>{t(e ? 'identityRealms.open' : 'identityRealms.closed')}</Tag>,
          },
          { title: t('identityRealms.applied'), dataIndex: 'appliedFingerprint', render: short },
          { title: t('identityRealms.error'), dataIndex: 'error', render: (e?: string | null) => e ?? '' },
          {
            title: '',
            key: 'action',
            render: (_: unknown, r: RealmSyncStatus) => (
              <ConfirmButton
                size="small"
                loading={sync.isPending && sync.variables?.tenantId === r.tenantId}
                title={t('identityRealms.confirmOne')}
                onConfirm={() => sync.mutate({ tenantId: r.tenantId, force: true })}
              >
                {t('identityRealms.sync')}
              </ConfirmButton>
            ),
          },
        ]}
      />
    </Card>
  );
}
