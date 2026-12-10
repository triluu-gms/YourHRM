import { Alert, Button, Drawer, Space, Table, Tag, Typography } from 'antd';
import { HistoryOutlined, UserOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DescriptionList } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { ENCRYPTED_CHANGED, MASKED, type AuditEvent } from './api';
import { Actor } from './Actor';
import { actionLabel, moduleLabel } from './labels';
import { AUDIT_NS } from './i18n';

/** One field of the change: a before/after pair (row audit) or a single value (business action details). */
export interface ChangeRow {
  field: string;
  kind: 'diff' | 'value' | 'masked' | 'encrypted';
  before?: unknown;
  after?: unknown;
  value?: unknown;
  pii?: string;
}

function isDiff(v: unknown): v is { old?: unknown; new?: unknown; pii?: string } {
  return typeof v === 'object' && v !== null && !Array.isArray(v) && ('old' in v || 'new' in v);
}

/**
 * Splits the event's `change` into rows. Row audit writes `{column: {old, new}}`, encrypted columns
 * `{column: "<encrypted:changed>"}`; the backend replaces P2 / P3 values with `<masked>` and tags them `pii` when the
 * reader lacks `core.audit.view_sensitive` — masked values never reach the browser, the screen only labels them.
 */
export function changeRows(change: Record<string, unknown> | null | undefined): ChangeRow[] {
  return Object.entries(change ?? {})
    .sort(([a], [b]) => a.localeCompare(b))
    .map(([field, v]): ChangeRow => {
      if (v === ENCRYPTED_CHANGED) return { field, kind: 'encrypted' };
      if (isDiff(v)) {
        if (v.old === MASKED || v.new === MASKED) return { field, kind: 'masked', pii: v.pii };
        return { field, kind: 'diff', before: v.old, after: v.new };
      }
      return { field, kind: 'value', value: v };
    });
}

function show(v: unknown, empty: string) {
  if (v === null || v === undefined || v === '') return <Typography.Text type="secondary">{empty}</Typography.Text>;
  if (typeof v === 'object') return <Typography.Text code>{JSON.stringify(v)}</Typography.Text>;
  return String(v);
}

/** One audit event: who, what, where from, and its masked before/after values. */
export function AuditEventDrawer({
  event,
  onClose,
  onRecordHistory,
  onActorHistory,
}: {
  event: AuditEvent;
  onClose: () => void;
  onRecordHistory: (e: AuditEvent) => void;
  onActorHistory: (e: AuditEvent) => void;
}) {
  const { t } = useTranslation(AUDIT_NS);
  const rows = changeRows(event.change);
  const isDiffEvent = rows.some((r) => r.kind === 'diff' || r.kind === 'masked' || r.kind === 'encrypted');
  const empty = t('detail.empty');

  return (
    <Drawer open width={760} title={t('detail.title')} onClose={onClose} destroyOnClose>
      <Space direction="vertical" size="middle" style={{ width: '100%' }}>
        <DescriptionList
          column={{ xs: 1, sm: 1, md: 2, lg: 2, xl: 2 }}
          items={[
            { label: t('field.occurredAt'), value: formatDateTime(event.occurredAt) },
            { label: t('field.action'), value: `${actionLabel(t, event.action)} (${event.action})` },
            { label: t('field.actor'), value: <Actor event={event} /> },
            { label: t('field.actorType'), value: t(`actorType.${event.actorType}`, { defaultValue: event.actorType }) },
            { label: t('field.module'), value: event.module ? moduleLabel(t, event.module) : null },
            { label: t('field.objectType'), value: event.objectType },
            { label: t('field.objectId'), value: event.objectId ? <Typography.Text copyable>{event.objectId}</Typography.Text> : null, span: 2 },
            { label: t('field.legalEntityId'), value: event.legalEntityId, hideEmpty: true },
            { label: t('field.channel'), value: event.channel ? t(`channel.${event.channel}`, { defaultValue: event.channel }) : null },
            { label: t('field.clientIp'), value: event.clientIp },
            { label: t('field.userAgent'), value: event.userAgent, span: 2, hideEmpty: true },
            { label: t('field.correlationId'), value: event.correlationId ? <Typography.Text copyable>{event.correlationId}</Typography.Text> : null, hideEmpty: true },
            { label: t('field.requestId'), value: event.requestId, hideEmpty: true },
            { label: t('field.purpose'), value: event.purpose, hideEmpty: true },
            { label: t('field.operatorId'), value: event.operatorId, hideEmpty: true },
            { label: t('field.supportGrantId'), value: event.supportGrantId, hideEmpty: true },
            { label: t('field.onBehalfOfId'), value: event.onBehalfOfId, hideEmpty: true },
            { label: t('field.chainSeq'), value: event.chainSeq ?? <Tag>{t('field.unsealed')}</Tag> },
            { label: t('field.sensitiveRead'), value: event.sensitiveRead ? <Tag color="orange">✓</Tag> : null, hideEmpty: true },
          ]}
        />

        <Space wrap>
          {event.objectId ? (
            <Button icon={<HistoryOutlined />} onClick={() => onRecordHistory(event)}>
              {t('detail.recordHistory')}
            </Button>
          ) : null}
          {event.actorId ? (
            <Button icon={<UserOutlined />} onClick={() => onActorHistory(event)}>
              {t('detail.actorHistory')}
            </Button>
          ) : null}
        </Space>

        {event.masked ? <Alert type="info" showIcon message={t('detail.maskedAlert')} /> : null}

        <Typography.Title level={5} style={{ margin: 0 }}>
          {isDiffEvent ? t('detail.changes') : t('detail.details')}
        </Typography.Title>
        {rows.length === 0 ? (
          <Typography.Text type="secondary">{t('detail.noChange')}</Typography.Text>
        ) : (
          <Table<ChangeRow>
            size="small"
            rowKey="field"
            pagination={false}
            dataSource={rows}
            columns={
              isDiffEvent
                ? [
                    { title: t('detail.column'), dataIndex: 'field', render: (f: string) => <Typography.Text code>{f}</Typography.Text> },
                    {
                      title: t('detail.before'),
                      key: 'before',
                      render: (_, r) => cell(r, 'before'),
                    },
                    {
                      title: t('detail.after'),
                      key: 'after',
                      render: (_, r) => cell(r, 'after'),
                    },
                  ]
                : [
                    { title: t('detail.column'), dataIndex: 'field', render: (f: string) => <Typography.Text code>{f}</Typography.Text> },
                    { title: t('detail.value'), key: 'value', render: (_, r) => cell(r, 'value') },
                  ]
            }
          />
        )}
      </Space>
    </Drawer>
  );

  function cell(r: ChangeRow, side: 'before' | 'after' | 'value') {
    if (r.kind === 'masked') return <Tag color="default">{t('detail.masked', { pii: r.pii ?? 'PII' })}</Tag>;
    if (r.kind === 'encrypted') return side === 'before' ? null : <Tag color="purple">{t('detail.encrypted')}</Tag>;
    if (r.kind === 'value') return show(r.value, empty);
    return show(side === 'before' ? r.before : r.after, empty);
  }
}
