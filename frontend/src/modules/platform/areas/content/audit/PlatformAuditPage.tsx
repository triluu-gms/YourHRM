import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Input, Space, Tabs, Tag, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import { TenantSelect, useTenantName } from '../shared/operator';
import type { AccessEntry } from '../support/api';
import { CONTENT_NS } from '../i18n';
import type { PlatformEvent } from './api';
import { useOperatorAccess, usePlatformEvents, useVerifyChain } from './queries';

const LIMIT = 200;

interface Filter {
  range?: [Dayjs, Dayjs] | null;
  tenantId?: UUID;
  actorId?: string;
  action?: string;
}

const rangeParams = (f: Filter) => ({
  from: f.range?.[0]?.startOf('day').toISOString(),
  to: f.range?.[1]?.endOf('day').toISOString(),
});

/** Platform audit for the security officer: event search, chain verification, operator access across tenants (US-SAAS-020). */
export function PlatformAuditPage() {
  const { t } = useTranslation(CONTENT_NS);
  return (
    <div>
      <PageHeader title={t('audit.title')} subTitle={t('audit.subTitle')} />
      <Tabs
        items={[
          { key: 'events', label: t('audit.tabEvents'), children: <EventsTab /> },
          { key: 'access', label: t('audit.tabAccess'), children: <AccessTab /> },
        ]}
      />
    </div>
  );
}

function FilterBar({ value, onChange, actorLabel }: { value: Filter; onChange: (f: Filter) => void; actorLabel: string }) {
  const { t } = useTranslation(CONTENT_NS);
  const [draft, setDraft] = useState<Filter>(value);
  return (
    <Space wrap style={{ marginBottom: 12 }}>
      <DatePicker.RangePicker format="DD/MM/YYYY" aria-label={t('audit.period')} value={draft.range ?? null} onChange={(r) => setDraft({ ...draft, range: r as [Dayjs, Dayjs] | null })} />
      <TenantSelect aria-label={t('support.tenant')} placeholder={t('support.tenant')} style={{ width: 240 }} value={draft.tenantId} onChange={(v) => setDraft({ ...draft, tenantId: v as UUID | undefined })} />
      <Input aria-label={actorLabel} placeholder={actorLabel} style={{ width: 300 }} value={draft.actorId} onChange={(e) => setDraft({ ...draft, actorId: e.target.value })} />
      <Input aria-label={t('audit.action')} placeholder={t('audit.action')} style={{ width: 220 }} value={draft.action} onChange={(e) => setDraft({ ...draft, action: e.target.value })} />
      <Button type="primary" onClick={() => onChange(draft)}>
        {t('common.search')}
      </Button>
    </Space>
  );
}

function EventsTab() {
  const { t } = useTranslation(CONTENT_NS);
  const tenantName = useTenantName();
  const [filter, setFilter] = useState<Filter>({});
  const q = usePlatformEvents({ ...rangeParams(filter), tenantId: filter.tenantId, actorId: filter.actorId?.trim() || undefined, action: filter.action?.trim() || undefined, limit: LIMIT });
  return (
    <>
      <VerifyCard />
      <FilterBar value={filter} onChange={setFilter} actorLabel={t('audit.actorId')} />
      <DataTable<PlatformEvent>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        expandable={{ expandedRowRender: (e) => <pre style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{JSON.stringify(e.detail ?? {}, null, 2)}</pre> }}
        columns={[
          { title: t('audit.seq'), dataIndex: 'chainSeq', render: (s?: number | null) => (s == null ? <Tag>{t('audit.unsealedTag')}</Tag> : `#${s}`) },
          { title: t('audit.occurredAt'), dataIndex: 'occurredAt', render: (d: string) => formatDateTime(d) },
          { title: t('audit.action'), dataIndex: 'action', render: (a: string) => <Typography.Text code>{a}</Typography.Text> },
          { title: t('audit.actor'), key: 'actor', render: (_: unknown, e) => `${t(`audit.actorType.${e.actorType}`, { defaultValue: e.actorType })}${e.actorId ? ` · ${e.actorId.slice(0, 8)}` : ''}` },
          { title: t('support.tenant'), dataIndex: 'tenantId', render: (id?: UUID | null) => (id ? tenantName(id) : '—') },
          { title: t('audit.clientIp'), dataIndex: 'clientIp', render: (ip?: string | null) => ip ?? '—' },
        ]}
      />
      {q.data && q.data.length >= LIMIT ? <Typography.Text type="secondary">{t('audit.limited', { limit: LIMIT })}</Typography.Text> : null}
    </>
  );
}

function VerifyCard() {
  const { t } = useTranslation(CONTENT_NS);
  const verify = useVerifyChain();
  const v = verify.data;
  return (
    <Card size="small" style={{ marginBottom: 16 }}>
      <Space wrap>
        <Button onClick={() => verify.mutate()} loading={verify.isPending}>
          {t('audit.verify')}
        </Button>
        <Typography.Text type="secondary">{t('audit.verifyHint')}</Typography.Text>
      </Space>
      {verify.error ? <ProblemAlert error={verify.error} style={{ marginTop: 12 }} /> : null}
      {v ? (
        v.firstBroken == null ? (
          <Alert style={{ marginTop: 12 }} type="success" showIcon message={t('audit.intact', { seq: formatNumber(v.lastSeq) })} description={v.unsealed ? t('audit.unsealed', { count: v.unsealed }) : undefined} />
        ) : (
          <Alert style={{ marginTop: 12 }} type="error" showIcon message={t('audit.broken', { seq: formatNumber(v.firstBroken) })} description={t('audit.brokenHint')} />
        )
      ) : null}
    </Card>
  );
}

function AccessTab() {
  const { t } = useTranslation(CONTENT_NS);
  const tenantName = useTenantName();
  const [filter, setFilter] = useState<Filter>({});
  const q = useOperatorAccess({ ...rangeParams(filter), tenantId: filter.tenantId, operatorId: filter.actorId?.trim() || undefined, action: filter.action?.trim() || undefined, limit: LIMIT });
  return (
    <>
      <FilterBar value={filter} onChange={setFilter} actorLabel={t('audit.operatorId')} />
      <DataTable<AccessEntry>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        expandable={{ rowExpandable: (e) => !!e.detail, expandedRowRender: (e) => <pre style={{ margin: 0, whiteSpace: 'pre-wrap' }}>{JSON.stringify(e.detail ?? {}, null, 2)}</pre> }}
        columns={[
          { title: t('audit.occurredAt'), dataIndex: 'occurredAt', render: (d: string) => formatDateTime(d) },
          { title: t('support.tenant'), dataIndex: 'tenantId', render: (id: UUID) => tenantName(id) },
          { title: t('audit.operator'), key: 'op', render: (_: unknown, e) => e.operatorName ?? e.operatorId.slice(0, 8) },
          {
            title: t('audit.accessType'),
            dataIndex: 'accessType',
            render: (a: string) => <Tag color={a === 'BREAK_GLASS' ? 'red' : 'blue'}>{t(`audit.accessTypeValue.${a}`, { defaultValue: a })}</Tag>,
          },
          { title: t('audit.action'), dataIndex: 'action' },
          { title: t('support.ticketRef'), dataIndex: 'ticketRef', render: (r?: string | null) => r ?? '—' },
          { title: t('support.reason'), dataIndex: 'reason', render: (r?: string | null) => r ?? '' },
          { title: t('support.modules'), dataIndex: 'modules', render: (m: string[]) => m.join(', ') },
          { title: t('audit.objectType'), dataIndex: 'objectType', render: (o?: string | null) => o ?? '' },
        ]}
      />
    </>
  );
}
