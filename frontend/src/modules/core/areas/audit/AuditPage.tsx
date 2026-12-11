import { useMemo, useState } from 'react';
import { Alert, Button, DatePicker, Form, Input, Select, Space, Switch, Tooltip, Typography } from 'antd';
import { EyeOutlined, SafetyCertificateOutlined, SearchOutlined } from '@ant-design/icons';
import { useQuery } from '@tanstack/react-query';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, usePaging } from '@/shared/components';
import { DATE_FORMAT, formatDateTime, ISO_DATE } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { userSearchOptions } from '../access/queries';
import { CHANNELS, type AuditEvent, type AuditFilter, type Channel } from './api';
import { useAuditFacets, useAuditSearch } from './queries';
import { AuditEventDrawer } from './AuditEventDrawer';
import { Actor } from './Actor';
import { AuditExportButton } from './AuditExportButton';
import { actionLabel, moduleLabel, shortId } from './labels';
import { AUDIT_NS } from './i18n';

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

/** The default period: the last 30 days, today included (the backend's own default for an open search). */
export function defaultFilter(): AuditFilter {
  const today = dayjs();
  return { from: today.subtract(29, 'day').format(ISO_DATE), to: today.format(ISO_DATE) };
}

interface FormValues {
  range?: [Dayjs | null, Dayjs | null];
  userId?: UUID;
  module?: string;
  objectType?: string;
  objectId?: string;
  action?: string;
  channel?: Channel;
  clientIp?: string;
  correlationId?: string;
  security?: boolean;
}

function toForm(f: AuditFilter): FormValues {
  return {
    range: f.from || f.to ? [f.from ? dayjs(f.from) : null, f.to ? dayjs(f.to) : null] : undefined,
    userId: f.userId,
    module: f.module,
    objectType: f.objectType,
    objectId: f.objectId,
    action: f.action,
    channel: f.channel,
    clientIp: f.clientIp,
    correlationId: f.correlationId,
    security: f.security ?? false,
  };
}

function fromForm(v: FormValues): AuditFilter {
  const blank = (s?: string) => (s && s.trim() !== '' ? s.trim() : undefined);
  return {
    from: v.range?.[0] ? v.range[0].format(ISO_DATE) : undefined,
    to: v.range?.[1] ? v.range[1].format(ISO_DATE) : undefined,
    userId: v.userId || undefined,
    module: v.module || undefined,
    objectType: v.objectType || undefined,
    objectId: blank(v.objectId),
    action: v.action || undefined,
    channel: v.channel || undefined,
    clientIp: blank(v.clientIp),
    correlationId: blank(v.correlationId),
    security: v.security || undefined,
  };
}

/**
 * Audit log (BR-CORE-093, US-CORE-092..094): search the tenant's tamper-evident audit by period, user, module, entity,
 * record, action and channel; page through the results; open an event to see its masked before/after values; export
 * the same filter through the SaaS report framework (BR-SAAS-046). Every search and export is audited by the backend.
 */
export function AuditPage({ initial }: { initial?: AuditFilter }) {
  const { t } = useTranslation(AUDIT_NS);
  const [form] = Form.useForm<FormValues>();
  const start = useMemo(() => ({ ...defaultFilter(), ...(initial ?? {}) }), [initial]);
  const [filter, setFilter] = useState<AuditFilter>(start);
  const [more, setMore] = useState(Boolean(start.channel || start.clientIp || start.correlationId || start.objectId));
  const [selected, setSelected] = useState<AuditEvent | null>(null);
  const paging = usePaging(50);
  const search = useAuditSearch(filter, paging.page, paging.size);
  const facets = useAuditFacets(filter.from, filter.to);
  const chosenModule = Form.useWatch('module', form);

  const apply = (next: AuditFilter) => {
    setFilter(next);
    form.setFieldsValue(toForm(next));
    setMore(Boolean(next.channel || next.clientIp || next.correlationId || next.objectId) || more);
    paging.reset();
  };

  const moduleOptions = (facets.data?.modules ?? []).map((m) => ({ value: m.module, label: moduleLabel(t, m.module) }));
  if (filter.module && !moduleOptions.some((o) => o.value === filter.module)) {
    moduleOptions.push({ value: filter.module, label: moduleLabel(t, filter.module) });
  }
  const objectTypes = (facets.data?.modules ?? [])
    .filter((m) => !chosenModule || m.module === chosenModule)
    .flatMap((m) => m.objectTypes);
  const typeOptions = [...new Set(objectTypes)].sort().map((o) => ({ value: o, label: o }));
  const actionOptions = (facets.data?.actions ?? []).map((a) => ({ value: a, label: actionLabel(t, a) }));
  const anyMasked = search.data?.items.some((e) => e.masked) ?? false;

  return (
    <div>
      <PageHeader title={t('page.title')} subTitle={t('page.subtitle')} extra={<AuditExportButton filter={filter} />} />

      <Form<FormValues>
        form={form}
        layout="vertical"
        initialValues={toForm(start)}
        onFinish={(v) => apply(fromForm(v))}
        style={{ marginBottom: 8 }}
      >
        <Space wrap align="end" size="middle">
          <Form.Item name="range" label={t('filter.range')} extra={t('page.rangeHint')} style={{ marginBottom: 8 }}>
            <DatePicker.RangePicker format={DATE_FORMAT} allowEmpty={[true, true]} />
          </Form.Item>
          <Form.Item name="userId" label={t('filter.user')} style={{ marginBottom: 8 }}>
            <ActorSelect />
          </Form.Item>
          <Form.Item name="module" label={t('filter.module')} style={{ marginBottom: 8 }}>
            <Select
              allowClear
              style={{ width: 180 }}
              placeholder={t('filter.any')}
              options={moduleOptions}
              onChange={() => form.setFieldValue('objectType', undefined)}
            />
          </Form.Item>
          <Form.Item name="objectType" label={t('filter.objectType')} style={{ marginBottom: 8 }}>
            <Select allowClear showSearch style={{ width: 200 }} placeholder={t('filter.any')} options={typeOptions} />
          </Form.Item>
          <Form.Item name="action" label={t('filter.action')} style={{ marginBottom: 8 }}>
            <Select
              allowClear
              showSearch
              optionFilterProp="label"
              style={{ width: 220 }}
              placeholder={t('filter.any')}
              options={actionOptions}
            />
          </Form.Item>
          <Form.Item name="security" label={t('filter.security')} valuePropName="checked" style={{ marginBottom: 8 }}>
            <Switch />
          </Form.Item>
        </Space>
        {more ? (
          <Space wrap align="end" size="middle">
            <Form.Item
              name="objectId"
              label={t('filter.objectId')}
              rules={[{ pattern: UUID_RE, message: t('filter.objectIdInvalid') }]}
              style={{ marginBottom: 8 }}
            >
              <Input allowClear style={{ width: 320 }} />
            </Form.Item>
            <Form.Item name="channel" label={t('filter.channel')} style={{ marginBottom: 8 }}>
              <Select
                allowClear
                style={{ width: 160 }}
                placeholder={t('filter.any')}
                options={CHANNELS.map((c) => ({ value: c, label: t(`channel.${c}`) }))}
              />
            </Form.Item>
            <Form.Item name="clientIp" label={t('filter.clientIp')} style={{ marginBottom: 8 }}>
              <Input allowClear style={{ width: 180 }} />
            </Form.Item>
            <Form.Item name="correlationId" label={t('filter.correlationId')} style={{ marginBottom: 8 }}>
              <Input allowClear style={{ width: 260 }} />
            </Form.Item>
          </Space>
        ) : null}
        <Space>
          <Button type="primary" htmlType="submit" icon={<SearchOutlined />}>
            {t('page.search')}
          </Button>
          <Button onClick={() => apply(defaultFilter())}>{t('page.reset')}</Button>
          <Button type="link" onClick={() => setMore((m) => !m)}>
            {more ? t('page.less') : t('page.more')}
          </Button>
        </Space>
      </Form>

      {anyMasked ? <Alert type="info" showIcon message={t('page.maskedHint')} style={{ marginBottom: 12 }} /> : null}

      <DataTable<AuditEvent>
        data={search.data?.items}
        isLoading={search.isLoading}
        error={search.error}
        paging={{ ...paging, hasMore: search.data?.hasMore ?? false }}
        onRow={(e) => ({ onDoubleClick: () => setSelected(e) })}
        columns={[
          { title: t('field.occurredAt'), dataIndex: 'occurredAt', render: (v: string) => formatDateTime(v) },
          { title: t('field.actor'), key: 'actor', render: (_, e) => <Actor event={e} /> },
          {
            title: t('field.action'),
            dataIndex: 'action',
            render: (a: string, e) => (
              <Space size={4}>
                <Tooltip title={a}>
                  <span>{actionLabel(t, a)}</span>
                </Tooltip>
                {e.sensitiveRead ? <SafetyCertificateOutlined title={t('field.sensitiveRead')} /> : null}
              </Space>
            ),
          },
          { title: t('field.module'), dataIndex: 'module', render: (m?: string | null) => (m ? moduleLabel(t, m) : '—') },
          { title: t('field.objectType'), dataIndex: 'objectType', render: (o?: string | null) => o ?? '—' },
          {
            title: t('field.objectId'),
            dataIndex: 'objectId',
            render: (id?: string | null) => (id ? <Typography.Text code title={id}>{shortId(id)}</Typography.Text> : '—'),
          },
          { title: t('field.channel'), dataIndex: 'channel', render: (c?: string | null) => (c ? t(`channel.${c}`, { defaultValue: c }) : '—') },
          { title: t('field.clientIp'), dataIndex: 'clientIp', render: (ip?: string | null) => ip ?? '—' },
          {
            key: 'view',
            fixed: 'right',
            render: (_, e) => (
              <Button
                size="small"
                icon={<EyeOutlined />}
                aria-label={t('detail.title')}
                onClick={() => setSelected(e)}
              />
            ),
          },
        ]}
      />

      {selected ? (
        <AuditEventDrawer
          event={selected}
          onClose={() => setSelected(null)}
          onRecordHistory={(e) => {
            setSelected(null);
            apply({ module: e.module ?? undefined, objectType: e.objectType ?? undefined, objectId: e.objectId ?? undefined });
          }}
          onActorHistory={(e) => {
            setSelected(null);
            apply({ userId: e.actorId ?? undefined });
          }}
        />
      ) : null}
    </div>
  );
}

/**
 * Picks the acting user from the tenant's users (`GET /core/users`). Without `core.user.view` the list cannot be
 * read; the filter is then unavailable (a known id still filters, e.g. from "Activity of this user").
 */
function ActorSelect({ value, onChange, id }: { value?: UUID; onChange?: (v: UUID | undefined) => void; id?: string }) {
  const { t } = useTranslation(AUDIT_NS);
  const canViewUsers = usePermission(P.USER_VIEW);
  const [q, setQ] = useState('');
  const users = useQuery({ ...userSearchOptions({ q: q.trim() || undefined, page: 0, size: 20 }), enabled: canViewUsers });
  const options = (users.data?.items ?? []).map((u) => ({
    value: u.id,
    label: u.displayName ? `${u.displayName} (${u.login})` : u.login,
  }));
  if (value && !options.some((o) => o.value === value)) options.unshift({ value, label: shortId(value) });
  return (
    <Select
      id={id}
      showSearch
      allowClear
      filterOption={false}
      style={{ width: 260 }}
      value={value}
      disabled={!canViewUsers && !value}
      placeholder={canViewUsers ? t('filter.userSearch') : t('filter.userUnavailable')}
      onSearch={setQ}
      onChange={(v) => onChange?.(v ?? undefined)}
      loading={users.isFetching}
      options={options}
    />
  );
}
