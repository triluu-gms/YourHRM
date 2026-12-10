import { useState } from 'react';
import { Button, Card, Col, DatePicker, Row, Space, Statistic, Tabs, Tag } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { SECURITY_EVENT_TYPES, identityApi, type SecurityActionRow, type SecurityEventRow } from './api';
import { useSecurityReport } from './queries';
import { CodeLabel, UserName, download } from './components';
import { PRIVACY_NS } from './i18n';

/** The report window is at most 92 days (`SecurityReportService`). */
export const MAX_WINDOW_DAYS = 92;

/** Security and login activity: events, lockouts, MFA adoption and admin actions, with CSV export (US-SAAS-029). */
export function SecurityReportPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().subtract(30, 'day').startOf('day'), dayjs().endOf('day')]);
  const [exporting, setExporting] = useState(false);
  const params = { from: range[0].startOf('day').toISOString(), to: range[1].endOf('day').toISOString() };
  const q = useSecurityReport(params);
  const r = q.data;

  const exportCsv = async () => {
    setExporting(true);
    try {
      await download(() => identityApi.reportCsv(params), 'security-report.csv');
    } catch (e) {
      feedback.failed(e);
    } finally {
      setExporting(false);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('report.title')}
        subTitle={t('report.subTitle')}
        extra={
          <PermissionGate anyOf={P.SECURITY_REPORT_EXPORT}>
            <Button icon={<DownloadOutlined />} loading={exporting} onClick={() => void exportCsv()}>
              {t('report.exportCsv')}
            </Button>
          </PermissionGate>
        }
      />
      <Space wrap style={{ marginBottom: 12 }}>
        <DatePicker.RangePicker
          format={DATE_FORMAT}
          allowClear={false}
          value={range}
          aria-label={t('report.window')}
          disabledDate={(d) => d.isAfter(dayjs(), 'day')}
          onChange={(v) => {
            if (!v || !v[0] || !v[1]) return;
            const from = v[1].diff(v[0], 'day') > MAX_WINDOW_DAYS ? v[1].subtract(MAX_WINDOW_DAYS, 'day') : v[0];
            setRange([from, v[1]]);
          }}
        />
        <span>{t('report.maxWindow', { days: MAX_WINDOW_DAYS })}</span>
      </Space>
      <ProblemAlert error={q.error} style={{ marginBottom: 12 }} />
      <Row gutter={[12, 12]} style={{ marginBottom: 16 }}>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic title={t('report.activeUsers')} value={r?.activeUsers ?? 0} loading={q.isLoading} />
          </Card>
        </Col>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic title={t('report.lockedUsers')} value={r?.lockedUsers ?? 0} loading={q.isLoading} />
          </Card>
        </Col>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic title={t('report.mfaEnrolled')} value={r?.mfaEnrolled ?? 0} suffix={`/ ${r?.mfaRequired ?? 0}`} loading={q.isLoading} />
          </Card>
        </Col>
        <Col xs={12} md={6}>
          <Card size="small">
            <Statistic title={t('report.mfaMissing')} value={r?.mfaMissing ?? 0} valueStyle={r && r.mfaMissing > 0 ? { color: '#cf1322' } : undefined} loading={q.isLoading} />
          </Card>
        </Col>
      </Row>
      <Space wrap style={{ marginBottom: 16 }}>
        {SECURITY_EVENT_TYPES.map((type) => (
          <Tag key={type} color={type === 'LOGIN_ERROR' || type === 'LOCKOUT' ? 'red' : 'blue'}>
            {t(`eventType.${type}`)}: {r?.counts?.[type] ?? 0}
          </Tag>
        ))}
      </Space>
      <Tabs
        items={[
          {
            key: 'events',
            label: t('report.events', { count: r?.events.length ?? 0 }),
            children: (
              <DataTable<SecurityEventRow>
                rowKey={(e) => `${e.at}:${e.type}:${e.userAccountId ?? e.login ?? ''}`}
                data={r?.events}
                isLoading={q.isLoading}
                columns={[
                  { title: t('report.at'), dataIndex: 'at', render: formatDateTime },
                  { title: t('report.type'), dataIndex: 'type', render: (s: string) => <CodeLabel group="eventType" code={s} /> },
                  { title: t('users.login'), dataIndex: 'login', render: (l?: string | null) => l ?? '—' },
                  { title: t('report.error'), dataIndex: 'error', render: (e?: string | null) => e ?? '—' },
                  { title: t('report.ip'), dataIndex: 'ipAddress', render: (e?: string | null) => e ?? '—' },
                ]}
              />
            ),
          },
          {
            key: 'actions',
            label: t('report.actions', { count: r?.actions.length ?? 0 }),
            children: (
              <DataTable<SecurityActionRow>
                rowKey={(a) => `${a.at}:${a.action}:${a.targetUserAccountId ?? ''}`}
                data={r?.actions}
                isLoading={q.isLoading}
                columns={[
                  { title: t('report.at'), dataIndex: 'at', render: formatDateTime },
                  { title: t('report.action'), dataIndex: 'action', render: (s: string) => <CodeLabel group="identityAction" code={s} /> },
                  { title: t('report.target'), dataIndex: 'targetUserAccountId', render: (id?: string | null) => <UserName id={id} /> },
                  { title: t('report.actor'), dataIndex: 'actorUserAccountId', render: (id?: string | null) => <UserName id={id} /> },
                  { title: t('report.outcome'), dataIndex: 'outcome', render: (s?: string | null) => <CodeLabel group="outcome" code={s} /> },
                ]}
              />
            ),
          },
        ]}
      />
    </div>
  );
}
