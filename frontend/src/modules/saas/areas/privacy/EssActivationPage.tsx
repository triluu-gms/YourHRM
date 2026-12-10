import { useState } from 'react';
import { Alert, Button, Input, Select, Space, Tabs, Tag } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback, usePaging } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { ACTIVATION_STATUSES, type ActivationItem, type BatchResult, type UserLookup } from './api';
import { useActivate, useActivations, useResendActivation, useUsers, useWithoutEmail } from './queries';
import { CodeLabel } from './components';
import { PRIVACY_NS } from './i18n';

const ACTIVATION_COLOURS: Record<string, string> = {
  SENT: 'blue',
  ALREADY_ACTIVE: 'green',
  SKIPPED_NO_EMAIL: 'orange',
  SKIPPED_STATUS: 'default',
  FAILED: 'red',
  NOT_FOUND: 'red',
};

/**
 * Bulk ESS activation by e-mail (US-SAAS-028): pick the users, send the activation, follow and resend; the employees
 * without e-mail get no ESS in Phase 1 and receive printed payslips (R3-05).
 */
export function EssActivationPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const canExecute = usePermission(P.ESS_ACTIVATION_EXECUTE);
  return (
    <div>
      <PageHeader title={t('ess.title')} subTitle={t('ess.subTitle')} />
      <Tabs
        destroyOnHidden
        items={[
          ...(canExecute ? [{ key: 'activate', label: t('ess.tabActivate'), children: <ActivateTab /> }] : []),
          { key: 'status', label: t('ess.tabStatus'), children: <StatusTab /> },
          { key: 'no-email', label: t('ess.tabWithoutEmail'), children: <WithoutEmailTab /> },
        ]}
      />
    </div>
  );
}

function ActivationColumns() {
  const { t } = useTranslation(PRIVACY_NS);
  return [
    { title: t('users.login'), dataIndex: 'login', render: (l?: string | null) => l ?? '—' },
    { title: t('users.name'), dataIndex: 'displayName', render: (n?: string | null) => n ?? '—' },
    {
      title: t('field.status'),
      dataIndex: 'status',
      render: (s: string) => <CodeLabel group="activationStatus" code={s} color={ACTIVATION_COLOURS[s] ?? 'default'} />,
    },
    { title: t('ess.reason'), dataIndex: 'reason', render: (r?: string | null) => (r ? t(`activationReason.${r}`, { defaultValue: r }) : '—') },
    { title: t('ess.expiresAt'), dataIndex: 'expiresAt', render: formatDateTime },
    { title: t('ess.sentCount'), dataIndex: 'sentCount' },
  ];
}

function ActivateTab() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const paging = usePaging(50);
  const [q, setQ] = useState('');
  const [status, setStatus] = useState<string | undefined>('INVITED');
  const [selected, setSelected] = useState<UUID[]>([]);
  const [result, setResult] = useState<BatchResult | null>(null);
  const users = useUsers({ q: q || undefined, status, page: paging.page, size: paging.size });
  const activate = useActivate();
  const columns = ActivationColumns();
  const send = async () => {
    try {
      const r = await activate.mutateAsync(selected);
      setResult(r);
      setSelected([]);
      feedback.done(t('ess.sent', { count: r.counts.SENT ?? 0 }));
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search allowClear aria-label={t('common.searchUser')} placeholder={t('common.searchUser')} style={{ width: 260 }} onSearch={(v) => { setQ(v); paging.reset(); }} />
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 180 }}
          value={status}
          onChange={(s) => { setStatus(s); paging.reset(); }}
          options={['INVITED', 'ACTIVE'].map((s) => ({ value: s, label: t(`userStatus.${s}`) }))}
        />
        <Button type="primary" disabled={selected.length === 0} loading={activate.isPending} onClick={() => void send()}>
          {t('ess.activate', { count: selected.length })}
        </Button>
      </Space>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('ess.activateHint')} />
      {result ? (
        <Alert
          type="success"
          showIcon
          closable
          onClose={() => setResult(null)}
          style={{ marginBottom: 12 }}
          message={t('ess.batchDone')}
          description={
            <Space wrap>
              {Object.entries(result.counts).map(([s, n]) => (
                <Tag key={s} color={ACTIVATION_COLOURS[s] ?? 'default'}>
                  {t(`activationStatus.${s}`, { defaultValue: s })}: {n}
                </Tag>
              ))}
            </Space>
          }
        />
      ) : null}
      {result ? <DataTable<ActivationItem> rowKey="userAccountId" data={result.items} columns={columns} style={{ marginBottom: 16 }} /> : null}
      <DataTable<UserLookup>
        data={users.data ? { items: users.data.items, page: users.data.page ?? paging.page, size: users.data.size ?? paging.size, total: users.data.total ?? users.data.items.length } : undefined}
        isLoading={users.isLoading}
        error={users.error}
        paging={paging}
        rowSelection={{ selectedRowKeys: selected, preserveSelectedRowKeys: true, onChange: (keys) => setSelected(keys as UUID[]) }}
        columns={[
          { title: t('users.login'), dataIndex: 'login' },
          { title: t('users.name'), dataIndex: 'displayName', render: (n?: string | null) => n ?? '—' },
          {
            title: t('users.email'),
            dataIndex: 'email',
            render: (e?: string | null) => e ?? <Tag color="orange">{t('ess.noEmail')}</Tag>,
          },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => t(`userStatus.${s}`, { defaultValue: s }) },
        ]}
      />
    </>
  );
}

function StatusTab() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [status, setStatus] = useState<string | undefined>();
  const q = useActivations({ status });
  const resend = useResendActivation();
  const columns = ActivationColumns();
  const doResend = async (i: ActivationItem) => {
    try {
      await resend.mutateAsync(i.userAccountId);
      feedback.done(t('ess.resent'));
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <>
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 220 }}
          value={status}
          onChange={setStatus}
          options={ACTIVATION_STATUSES.map((s) => ({ value: s, label: t(`activationStatus.${s}`) }))}
        />
      </Space>
      <DataTable<ActivationItem>
        rowKey="userAccountId"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          ...columns,
          {
            key: 'resend',
            render: (_: unknown, i: ActivationItem) =>
              i.status === 'SENT' ? (
                <PermissionGate anyOf={P.ESS_ACTIVATION_EXECUTE}>
                  <Button size="small" loading={resend.isPending && resend.variables === i.userAccountId} onClick={() => void doResend(i)}>
                    {t('ess.resend')}
                  </Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
    </>
  );
}

function WithoutEmailTab() {
  const { t } = useTranslation(PRIVACY_NS);
  const q = useWithoutEmail();
  const columns = ActivationColumns().slice(0, 2);
  return (
    <>
      <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('ess.withoutEmailHint', { count: q.data?.length ?? 0 })} />
      <DataTable<ActivationItem> rowKey="userAccountId" data={q.data} isLoading={q.isLoading} error={q.error} columns={columns} />
    </>
  );
}
