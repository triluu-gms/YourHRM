import { useState } from 'react';
import { Alert, Button, Drawer, Select, Space, Tag } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { GRANT_STATUSES, type GrantView } from './api';
import { useGrants, useRevokeGrant } from './queries';
import { CodeLabel, UserName } from './components';
import { PRIVACY_NS } from './i18n';

export const GRANT_COLOURS: Record<string, string> = {
  REQUESTED: 'gold',
  APPROVED: 'blue',
  ACTIVE: 'green',
  EXPIRED: 'default',
  REVOKED: 'red',
  REJECTED: 'red',
};

/** Only an approved or active grant can be revoked (`SupportGrantService.isOpen`); a request is rejected in the inbox. */
export const revocable = (g: GrantView) => ['APPROVED', 'ACTIVE'].includes(g.status);

/**
 * Platform support grants of this tenant (US-SAAS-016/017): status, revocation and the session summary. Approval is
 * a task in the Core workflow inbox (process `saas.SUPPORT_GRANT`).
 */
export function SupportGrantsPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [status, setStatus] = useState<string | undefined>();
  const [open, setOpen] = useState<GrantView | null>(null);
  const q = useGrants(status);
  const revoke = useRevokeGrant();
  const doRevoke = async (g: GrantView) => {
    try {
      const updated = await revoke.mutateAsync(g.id);
      feedback.done(t('grants.revoked'));
      if (open?.id === g.id) setOpen(updated);
    } catch (e) {
      feedback.failed(e);
    }
  };
  const pending = (q.data ?? []).filter((g) => g.status === 'REQUESTED').length;
  const revokeButton = (g: GrantView, size?: 'small') =>
    revocable(g) ? (
      <PermissionGate anyOf={P.SUPPORT_GRANT_REVOKE}>
        <ConfirmButton size={size} danger title={t('grants.revokeConfirm', { ticket: g.ticketRef })} loading={revoke.isPending} onConfirm={() => doRevoke(g)}>
          {t('grants.revoke')}
        </ConfirmButton>
      </PermissionGate>
    ) : null;
  return (
    <div>
      <PageHeader
        title={t('grants.title')}
        subTitle={t('grants.subTitle')}
        extra={
          <Link to="/core/workflow/tasks">
            <Button type="primary">{t('grants.openInbox')}</Button>
          </Link>
        }
      />
      {pending > 0 ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('grants.pending', { count: pending })} description={t('grants.approveHint')} /> : null}
      <Space wrap style={{ marginBottom: 12 }}>
        <Select
          allowClear
          aria-label={t('field.status')}
          placeholder={t('field.status')}
          style={{ width: 200 }}
          value={status}
          onChange={setStatus}
          options={GRANT_STATUSES.map((s) => ({ value: s, label: t(`grantStatus.${s}`) }))}
        />
      </Space>
      <DataTable<GrantView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('grants.ticket'), dataIndex: 'ticketRef' },
          { title: t('grants.operator'), dataIndex: 'operatorName', render: (n?: string | null) => n ?? '—' },
          { title: t('grants.modules'), dataIndex: 'modules', render: (m: string[]) => m.map((x) => <Tag key={x}>{t(`grantModule.${x}`, { defaultValue: x })}</Tag>) },
          {
            title: t('grants.access'),
            key: 'access',
            render: (_, g) => (
              <Space size={4}>
                <CodeLabel group="accessMode" code={g.accessMode} color={g.accessMode === 'READ_WRITE' ? 'orange' : 'default'} />
                {g.includesSensitive ? <Tag color="red">{t('grants.sensitive')}</Tag> : null}
                {g.allowsImpersonation ? <Tag color="volcano">{t('grants.impersonation')}</Tag> : null}
              </Space>
            ),
          },
          { title: t('grants.hours'), dataIndex: 'requestedHours', render: (h: number) => t('grants.hoursValue', { count: h }) },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <CodeLabel group="grantStatus" code={s} color={GRANT_COLOURS[s] ?? 'default'} /> },
          { title: t('grants.window'), key: 'window', render: (_, g) => (g.validFrom ? `${formatDateTime(g.validFrom)} – ${formatDateTime(g.validTo)}` : '—') },
          {
            key: 'actions',
            render: (_, g) => (
              <Space>
                <Button size="small" onClick={() => setOpen(g)}>
                  {t('grants.details')}
                </Button>
                {revokeButton(g, 'small')}
              </Space>
            ),
          },
        ]}
      />
      <Drawer open={!!open} width={640} title={open ? t('grants.detailTitle', { ticket: open.ticketRef }) : ''} onClose={() => setOpen(null)} destroyOnHidden extra={open ? revokeButton(open) : null}>
        {open ? <GrantDetail g={open} /> : null}
      </Drawer>
    </div>
  );
}

function GrantDetail({ g }: { g: GrantView }) {
  const { t } = useTranslation(PRIVACY_NS);
  const s = g.sessionSummary;
  return (
    <Space direction="vertical" style={{ width: '100%' }} size={16}>
      <DescriptionList
        column={1}
        items={[
          { label: t('field.status'), value: <CodeLabel group="grantStatus" code={g.status} color={GRANT_COLOURS[g.status] ?? 'default'} /> },
          { label: t('grants.operator'), value: g.operatorName },
          { label: t('grants.reason'), value: g.reason },
          { label: t('grants.modules'), value: g.modules.map((x) => t(`grantModule.${x}`, { defaultValue: x })).join(', ') },
          { label: t('grants.access'), value: <CodeLabel group="accessMode" code={g.accessMode} /> },
          { label: t('grants.sensitive'), value: g.includesSensitive ? t('common.yes') : t('common.no') },
          { label: t('grants.impersonation'), value: g.allowsImpersonation ? <Tag color="volcano">{t('grants.impersonationIncluded')}</Tag> : t('common.no') },
          { label: t('grants.requestedAt'), value: formatDateTime(g.createdAt) },
          { label: t('grants.decidedBy'), value: g.decidedBy ? <UserName id={g.decidedBy} /> : null },
          { label: t('grants.decidedAt'), value: formatDateTime(g.decidedAt) },
          { label: t('grants.decisionNote'), value: g.decisionNote },
          { label: t('grants.window'), value: g.validFrom ? `${formatDateTime(g.validFrom)} – ${formatDateTime(g.validTo)}` : null },
          { label: t('grants.firstUsedAt'), value: formatDateTime(g.firstUsedAt) },
          { label: t('grants.endedAt'), value: formatDateTime(g.endedAt) },
          { label: t('grants.endReason'), value: g.endReason ? <CodeLabel group="endReason" code={g.endReason} /> : null },
        ]}
      />
      {g.status === 'REQUESTED' ? (
        <Alert
          type="info"
          showIcon
          message={t('grants.approveHint')}
          action={
            <Link to="/core/workflow/tasks">
              <Button size="small">{t('grants.openInbox')}</Button>
            </Link>
          }
        />
      ) : null}
      {s ? (
        <DescriptionList
          title={t('grants.sessionSummary')}
          column={2}
          items={[
            { label: t('grants.requests'), value: s.requests ?? 0 },
            { label: t('grants.views'), value: s.views ?? 0 },
            { label: t('grants.changes'), value: s.changes ?? 0 },
            { label: t('grants.exports'), value: s.exports ?? 0 },
            { label: t('grants.firstAccess'), value: formatDateTime(s.firstAccessAt) },
            { label: t('grants.lastAccess'), value: formatDateTime(s.lastAccessAt) },
            ...(Array.isArray(s.impersonatedUsers)
              ? [
                  {
                    label: t('grants.impersonatedUsers'),
                    value: s.impersonatedUsers.length ? (
                      <Space direction="vertical" size={0}>
                        {(s.impersonatedUsers as string[]).map((id) => (
                          <UserName key={id} id={id} />
                        ))}
                      </Space>
                    ) : (
                      t('grants.noneImpersonated')
                    ),
                  },
                ]
              : []),
          ]}
        />
      ) : null}
    </Space>
  );
}
