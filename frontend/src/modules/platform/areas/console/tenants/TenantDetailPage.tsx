import { Button, Card, Select, Space, Spin, Tabs, Typography } from 'antd';
import { Link, useNavigate, useParams, useSearch } from '@tanstack/react-router';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import { DataTable, DescriptionList, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { allowedTargets, stateLabel, type Run, type Transition } from '../api';
import { useChangeState, usePurgeIdentity, useRuns, useTenant } from '../queries';
import { usePlatformRole } from '../session';
import { ConsoleProblem, ConsoleRoles, ConsoleStatus, ReasonModal, TenantStateTag, useConsoleFeedback } from '../common';
import { BillingPartiesTab } from './BillingPartiesTab';
import { CommercialTab } from './CommercialTab';
import { UsageTab } from './UsageTab';
import { ActivationsTab } from './ActivationsTab';
import { TenantOpsPanel } from '../ops/TenantOpsPanel';
import { DataLifecycleTab } from '../lifecycle/DataLifecycleTab';

/**
 * One tenant in the back-office (EP-SAAS-01/02): status and its history with state changes (US-SAAS-001), billing
 * parties (US-SAAS-003), subscriptions, modules and entitlements (US-SAAS-007/008), the usage report (US-SAAS-012),
 * owner activation links (US-SAAS-005), provisioning runs (US-SAAS-004) and, for SRE, ring, toggles and quotas.
 * Tabs follow the operator's roles.
 */
export function TenantDetailPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const { tenantId } = useParams({ strict: false }) as { tenantId: string };
  const search = useSearch({ strict: false }) as { tab?: string };
  const navigate = useNavigate();
  const q = useTenant(tenantId);
  const commercial = usePlatformRole(...ConsoleRoles.COMMERCIAL);
  const ops = usePlatformRole(...ConsoleRoles.OPS);

  if (q.isLoading) return <Spin />;
  if (!q.data) return <ConsoleProblem error={q.error} />;
  const { tenant } = q.data;

  const tabs = [
    { key: 'overview', label: t('tenant.tab.overview'), children: <OverviewTab /> },
    ...(commercial
      ? [
          { key: 'billing', label: t('tenant.tab.billing'), children: <BillingPartiesTab tenantId={tenantId} /> },
          { key: 'commercial', label: t('tenant.tab.commercial'), children: <CommercialTab tenantId={tenantId} /> },
          { key: 'usage', label: t('tenant.tab.usage'), children: <UsageTab tenantId={tenantId} /> },
        ]
      : []),
    { key: 'activations', label: t('tenant.tab.activations'), children: <ActivationsTab tenantId={tenantId} /> },
    { key: 'runs', label: t('tenant.tab.runs'), children: <RunsTab tenantId={tenantId} /> },
    ...(ops ? [{ key: 'ops', label: t('tenant.tab.ops'), children: <TenantOpsPanel tenantId={tenantId} /> }] : []),
    { key: 'lifecycle', label: t('tenant.tab.lifecycle'), children: <DataLifecycleTab tenantId={tenantId} /> },
  ];
  const active = tabs.some((x) => x.key === search.tab) ? search.tab : 'overview';

  return (
    <div>
      <PageHeader
        title={
          <Space>
            {tenant.name}
            <TenantStateTag state={tenant.state} mode={tenant.suspensionMode} />
          </Space>
        }
        subTitle={tenant.slug}
        breadcrumb={[{ label: t('catalogue.title'), to: '/platform/tenants' }, { label: tenant.name }]}
      />
      <Tabs
        activeKey={active}
        onChange={(tab) =>
          void navigate({ to: '/platform/tenants/$tenantId', params: { tenantId }, search: { tab }, replace: true })
        }
        items={tabs}
        destroyOnHidden
      />
    </div>
  );
}

/**
 * Purge, identity step (P8): PLATFORM_OPS deletes a TERMINATED tenant's identities, the own realm of a dedicated
 * tenant or the Organization and its own accounts of a shared one.
 */
function IdentityPurgeCard({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const q = useTenant(tenantId);
  const purge = usePurgeIdentity(tenantId);
  const feedback = useConsoleFeedback();
  const [open, setOpen] = useState(false);
  const ops = usePlatformRole(...ConsoleRoles.OPS);
  const tenant = q.data?.tenant;
  if (!ops || !tenant || tenant.identityPurgedAt || tenant.state !== 'TERMINATED') return null;
  const realm = tenant.identityRealm;
  const label = realm ? t('tenant.purgeIdentity') : t('tenant.purgeOrganization');

  const submit = async (reason: string) => {
    try {
      const r = await purge.mutateAsync({ reason });
      setOpen(false);
      if (r.status === 'FAILED') feedback.failed(new Error(t('tenant.identityPurgeFailed', { error: r.error ?? '' })));
      else if (realm) feedback.done(t('tenant.identityPurged', { realm }));
      else feedback.done(t('tenant.organizationPurged', { deleted: r.usersDeleted ?? 0, kept: r.usersKept ?? 0 }));
    } catch {
      // shown in the modal
    }
  };

  return (
    <Card size="small" title={label}>
      <Typography.Paragraph type="secondary">{realm ? t('tenant.purgeIdentityHint') : t('tenant.purgeOrganizationHint')}</Typography.Paragraph>
      <Button danger onClick={() => setOpen(true)}>
        {label}
      </Button>
      <ReasonModal
        open={open}
        title={realm ? t('tenant.purgeIdentityConfirm', { realm }) : t('tenant.purgeOrganizationConfirm', { name: tenant.name })}
        onCancel={() => {
          setOpen(false);
          purge.reset();
        }}
        onSubmit={(r) => void submit(r)}
        submitting={purge.isPending}
        error={purge.error}
        okText={label}
        danger
      />
    </Card>
  );
}

function OverviewTab() {
  const { t } = useTranslation(CONSOLE_NS);
  const { tenantId } = useParams({ strict: false }) as { tenantId: string };
  const q = useTenant(tenantId);
  const change = useChangeState(tenantId);
  const feedback = useConsoleFeedback();
  const [target, setTarget] = useState<string | undefined>();
  const [open, setOpen] = useState(false);
  const canChange = usePlatformRole(...ConsoleRoles.COMMERCIAL);
  if (!q.data) return null;
  const { tenant, transitions } = q.data;
  const targets = allowedTargets(tenant.state, tenant.suspensionMode);

  const submit = async (reason: string) => {
    if (!target) return;
    try {
      await change.mutateAsync({ target, reason });
      feedback.done(t('tenant.stateChanged', { state: t(`state.${target}`) }));
      setOpen(false);
      setTarget(undefined);
    } catch {
      // shown in the modal
    }
  };

  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <Card size="small">
        <DescriptionList
          size="small"
          column={{ xs: 1, md: 2, xl: 3 }}
          items={[
            { label: t('field.state'), value: <TenantStateTag state={tenant.state} mode={tenant.suspensionMode} /> },
            { label: t('field.tier'), value: tenant.tier ? t(`tier.${tenant.tier}`, { defaultValue: tenant.tier }) : null },
            {
              label: t('tenant.identityRealm'),
              value: !tenant.identityRealm
                ? tenant.identityPurgedAt
                  ? t('tenant.sharedRealmPurged', { at: formatDateTime(tenant.identityPurgedAt) })
                  : t('tenant.sharedRealm')
                : tenant.identityPurgedAt
                  ? t('tenant.identityRealmDeleted', { realm: tenant.identityRealm, at: formatDateTime(tenant.identityPurgedAt) })
                  : tenant.identityRealm,
            },
            { label: t('field.locale'), value: tenant.defaultLocale ? t(`locale.${tenant.defaultLocale}`, { defaultValue: tenant.defaultLocale }) : null },
            { label: t('field.timeZone'), value: tenant.timeZone },
            { label: t('field.createdAt'), value: formatDateTime(tenant.createdAt) },
            { label: t('tenant.activatedAt'), value: formatDateTime(tenant.activatedAt) },
            { label: t('tenant.stateChangedAt'), value: formatDateTime(tenant.stateChangedAt) },
          ]}
        />
      </Card>
      {canChange ? (
        <Card size="small" title={t('tenant.changeState')}>
          {targets.length === 0 ? (
            <Typography.Text type="secondary">{t('tenant.noTransition')}</Typography.Text>
          ) : (
            <Space wrap>
              <Select
                aria-label={t('tenant.targetState')}
                placeholder={t('tenant.targetState')}
                style={{ width: 260 }}
                value={target}
                onChange={setTarget}
                options={targets.map((s) => ({ value: s, label: t(`state.${s}`) }))}
              />
              <Button type="primary" danger={target !== 'ACTIVE'} disabled={!target} onClick={() => setOpen(true)}>
                {t('tenant.applyState')}
              </Button>
            </Space>
          )}
          <Typography.Paragraph type="secondary" style={{ marginTop: 8, marginBottom: 0 }}>
            {t('tenant.stateHint')}
          </Typography.Paragraph>
        </Card>
      ) : null}
      <IdentityPurgeCard tenantId={tenantId} />
      <ReasonModal
        open={open}
        title={target ? t('tenant.confirmState', { from: t(`state.${stateLabel(tenant.state, tenant.suspensionMode)}`), to: t(`state.${target}`) }) : ''}
        onCancel={() => {
          setOpen(false);
          change.reset();
        }}
        onSubmit={(r) => void submit(r)}
        submitting={change.isPending}
        error={change.error}
        danger={target !== 'ACTIVE'}
      />
      <Card size="small" title={t('tenant.history')}>
        <DataTable<Transition>
          data={transitions}
          columns={[
            { title: t('field.when'), dataIndex: 'occurredAt', render: (d: string) => formatDateTime(d) },
            {
              title: t('tenant.from'),
              key: 'from',
              render: (_: unknown, r) => (r.fromState ? <TenantStateTag state={r.fromState} mode={r.fromMode} /> : '—'),
            },
            { title: t('tenant.to'), key: 'to', render: (_: unknown, r) => <TenantStateTag state={r.toState} mode={r.toMode} /> },
            { title: t('field.reason'), dataIndex: 'reason' },
            {
              title: t('tenant.actor'),
              key: 'actor',
              render: (_: unknown, r) => (
                <span title={r.actorId ?? undefined}>{r.actorType ? t(`actor.${r.actorType}`, { defaultValue: r.actorType }) : '—'}</span>
              ),
            },
          ]}
        />
      </Card>
    </Space>
  );
}

function RunsTab({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const q = useRuns(tenantId);
  return (
    <DataTable<Run>
      data={q.data}
      isLoading={q.isLoading}
      error={q.error}
      columns={[
        {
          title: t('run.startedAt'),
          dataIndex: 'startedAt',
          render: (d: string, r) => (
            <Link to="/platform/tenants/runs/$runId" params={{ runId: r.id }}>
              {formatDateTime(d)}
            </Link>
          ),
        },
        { title: t('field.status'), dataIndex: 'status', render: (s: string) => <ConsoleStatus status={s} /> },
        { title: t('run.duration'), dataIndex: 'durationMs', render: (ms?: number | null) => (ms != null ? t('run.seconds', { seconds: Math.round(ms / 1000) }) : '—') },
        { title: t('run.error'), dataIndex: 'error' },
      ]}
    />
  );
}
