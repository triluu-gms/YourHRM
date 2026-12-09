import { useState } from 'react';
import { Button, DatePicker, Select, Space, Tabs, Tag, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { ACCESS_ACTIONS, supportApi, type AccessLogEntry, type AccessLogFilter } from './api';
import { useAccessLog, useGrants } from './queries';
import { CodeLabel, download } from './components';
import { PRIVACY_NS } from './i18n';

const ACTION_COLOURS: Record<string, string> = { SESSION_START: 'blue', VIEW: 'default', CHANGE: 'orange', EXPORT: 'purple', SESSION_END: 'green' };
const num = (v: unknown) => (typeof v === 'number' ? v : typeof v === 'string' && v !== '' ? Number(v) : 0);

/** Every operator access to this tenant, with filters, Excel export and the session summaries (US-SAAS-019, BR-SAAS-037). */
export function OperatorAccessLogPage() {
  const { t, i18n } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const grants = useGrants();
  const [range, setRange] = useState<[Dayjs, Dayjs] | null>([dayjs().subtract(30, 'day'), dayjs()]);
  const [operatorId, setOperatorId] = useState<UUID | undefined>();
  const [supportGrantId, setGrantId] = useState<UUID | undefined>();
  const [action, setAction] = useState<string | undefined>();
  const [exporting, setExporting] = useState(false);
  const filter: AccessLogFilter = {
    from: range ? range[0].startOf('day').toISOString() : undefined,
    to: range ? range[1].endOf('day').toISOString() : undefined,
    operatorId,
    supportGrantId,
    action,
    limit: 1000,
  };
  const q = useAccessLog(filter);
  const sessions = useAccessLog({ ...filter, action: 'SESSION_END' });

  const operators = new Map<UUID, string>();
  for (const g of grants.data ?? []) operators.set(g.operatorId, g.operatorName ?? g.ticketRef);
  for (const e of q.data ?? []) if (!operators.has(e.operatorId)) operators.set(e.operatorId, e.operatorName ?? '—');

  const exportExcel = async () => {
    setExporting(true);
    try {
      await download(() => supportApi.accessLogExcel(filter, i18n.language?.startsWith('en') ? 'en' : 'vi'), 'operator-access-log.xlsx');
    } catch (e) {
      feedback.failed(e);
    } finally {
      setExporting(false);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('accessLog.title')}
        subTitle={t('accessLog.subTitle')}
        extra={
          <PermissionGate anyOf={P.OPERATOR_ACCESS_LOG_EXPORT}>
            <Button icon={<DownloadOutlined />} loading={exporting} onClick={() => void exportExcel()}>
              {t('accessLog.export')}
            </Button>
          </PermissionGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <DatePicker.RangePicker format={DATE_FORMAT} value={range} aria-label={t('accessLog.period')} onChange={(v) => setRange(v && v[0] && v[1] ? [v[0], v[1]] : null)} />
        <Select
          allowClear
          aria-label={t('grants.operator')}
          placeholder={t('grants.operator')}
          style={{ width: 220 }}
          value={operatorId}
          onChange={setOperatorId}
          options={[...operators].map(([value, label]) => ({ value, label }))}
        />
        <Select
          allowClear
          aria-label={t('grants.ticket')}
          placeholder={t('grants.ticket')}
          style={{ width: 200 }}
          value={supportGrantId}
          onChange={setGrantId}
          options={(grants.data ?? []).map((g) => ({ value: g.id, label: g.ticketRef }))}
        />
        <Select
          allowClear
          aria-label={t('accessLog.action')}
          placeholder={t('accessLog.action')}
          style={{ width: 200 }}
          value={action}
          onChange={setAction}
          options={ACCESS_ACTIONS.map((a) => ({ value: a, label: t(`accessAction.${a}`) }))}
        />
      </Space>
      <Tabs
        items={[
          {
            key: 'log',
            label: t('accessLog.tabLog'),
            children: (
              <DataTable<AccessLogEntry>
                data={q.data}
                isLoading={q.isLoading}
                error={q.error}
                columns={[
                  { title: t('accessLog.at'), dataIndex: 'occurredAt', render: formatDateTime },
                  { title: t('grants.operator'), dataIndex: 'operatorName', render: (n?: string | null) => n ?? '—' },
                  { title: t('accessLog.accessType'), dataIndex: 'accessType', render: (a: string) => <CodeLabel group="accessType" code={a} /> },
                  { title: t('grants.ticket'), dataIndex: 'ticketRef', render: (r?: string | null) => r ?? '—' },
                  { title: t('accessLog.action'), dataIndex: 'action', render: (a: string) => <CodeLabel group="accessAction" code={a} color={ACTION_COLOURS[a] ?? 'default'} /> },
                  { title: t('grants.modules'), dataIndex: 'modules', render: (m: string[]) => (m ?? []).map((x) => <Tag key={x}>{t(`grantModule.${x}`, { defaultValue: x })}</Tag>) },
                  {
                    title: t('accessLog.what'),
                    key: 'what',
                    render: (_, e) => {
                      const path = e.detail && typeof e.detail.path === 'string' ? e.detail.path : null;
                      const method = e.detail && typeof e.detail.method === 'string' ? e.detail.method : '';
                      return path ? <Typography.Text code>{`${method} ${path}`.trim()}</Typography.Text> : (e.objectType ?? '—');
                    },
                  },
                  { title: t('grants.reason'), dataIndex: 'reason', render: (r?: string | null) => r ?? '—' },
                  { title: t('accessLog.ip'), dataIndex: 'clientIp', render: (r?: string | null) => r ?? '—' },
                ]}
              />
            ),
          },
          {
            key: 'sessions',
            label: t('accessLog.tabSessions'),
            children: (
              <DataTable<AccessLogEntry>
                data={sessions.data}
                isLoading={sessions.isLoading}
                error={sessions.error}
                columns={[
                  { title: t('accessLog.endedAt'), dataIndex: 'occurredAt', render: formatDateTime },
                  { title: t('grants.operator'), dataIndex: 'operatorName', render: (n?: string | null) => n ?? '—' },
                  { title: t('grants.ticket'), dataIndex: 'ticketRef', render: (r?: string | null) => r ?? '—' },
                  { title: t('grants.requests'), key: 'requests', render: (_, e) => num(e.detail?.requests) },
                  { title: t('grants.views'), key: 'views', render: (_, e) => num(e.detail?.views) },
                  { title: t('grants.changes'), key: 'changes', render: (_, e) => num(e.detail?.changes) },
                  { title: t('grants.exports'), key: 'exports', render: (_, e) => num(e.detail?.exports) },
                  {
                    title: t('grants.endReason'),
                    key: 'end',
                    render: (_, e) => <CodeLabel group="endReason" code={typeof e.detail?.endReason === 'string' ? e.detail.endReason : null} />,
                  },
                ]}
              />
            ),
          },
        ]}
      />
    </div>
  );
}
