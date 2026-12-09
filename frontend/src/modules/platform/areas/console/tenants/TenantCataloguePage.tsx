import { useState } from 'react';
import { Button, Input, Select, Space, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import type { TenantEntry } from '../api';
import { useCatalogue } from '../queries';
import { PlatformRoleGate, usePlatformRole } from '../session';
import { ConsoleProblem, ConsoleRoles, TenantStateTag, num } from '../common';

const STATES = ['PROVISIONING', 'TRIAL', 'ACTIVE', 'SUSPENDED', 'TERMINATING', 'TERMINATED'];

/**
 * Tenant catalogue (US-SAAS-013): state, plan, modules, legal entities with usage and billable persons of the latest
 * usage month, open support grants. Opening a tenant needs COMMERCIAL_ADMIN or PLATFORM_OPS.
 */
export function TenantCataloguePage() {
  const { t } = useTranslation(CONSOLE_NS);
  const [state, setState] = useState<string | undefined>();
  const [q, setQ] = useState('');
  const query = useCatalogue({ state, q: q.trim() || undefined });
  const canOpen = usePlatformRole(...ConsoleRoles.TENANT_VIEW);

  return (
    <div>
      <PageHeader
        title={t('catalogue.title')}
        subTitle={t('catalogue.subTitle')}
        extra={
          <PlatformRoleGate anyOf={ConsoleRoles.COMMERCIAL}>
            <Link to="/platform/tenants/new">
              <Button type="primary" icon={<PlusOutlined />}>
                {t('catalogue.provision')}
              </Button>
            </Link>
          </PlatformRoleGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <Input.Search
          allowClear
          aria-label={t('catalogue.search')}
          placeholder={t('catalogue.search')}
          style={{ width: 280 }}
          onSearch={setQ}
        />
        <Select
          allowClear
          aria-label={t('field.state')}
          placeholder={t('field.state')}
          style={{ width: 220 }}
          value={state}
          onChange={setState}
          options={STATES.map((s) => ({ value: s, label: t(`state.${s}`) }))}
        />
      </Space>
      <ConsoleProblem error={query.error} style={{ marginBottom: 12 }} />
      <DataTable<TenantEntry>
        data={query.data}
        isLoading={query.isLoading}
        columns={[
          {
            title: t('field.tenant'),
            dataIndex: 'name',
            render: (name: string, row) => (
              <div>
                {canOpen ? <Link to="/platform/tenants/$tenantId" params={{ tenantId: row.id }}>{name}</Link> : name}
                <div style={{ fontSize: 12, opacity: 0.65 }}>{row.slug}</div>
              </div>
            ),
          },
          { title: t('field.state'), dataIndex: 'state', render: (s: string) => <TenantStateTag state={s} /> },
          { title: t('field.plan'), dataIndex: 'planCode', render: (p?: string | null) => p ?? '—' },
          {
            title: t('field.modules'),
            dataIndex: 'modules',
            render: (mods: string[]) => (
              <Space size={2} wrap>
                {mods.map((m) => (
                  <Tag key={m}>{t(`module.${m}`, { defaultValue: m })}</Tag>
                ))}
              </Space>
            ),
          },
          { title: t('catalogue.legalEntities'), dataIndex: 'legalEntities', align: 'right' },
          {
            title: t('catalogue.billable'),
            dataIndex: 'billablePersons',
            align: 'right',
            render: (v: number | string | null | undefined, row) => (
              <span title={row.usageMonth ? t('catalogue.usageMonth', { month: formatDate(row.usageMonth) }) : undefined}>
                {num(v)}
              </span>
            ),
          },
          { title: t('catalogue.supportGrants'), dataIndex: 'openSupportGrants', align: 'right' },
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: (d?: string | null) => formatDate(d) },
        ]}
      />
    </div>
  );
}
