import { useState } from 'react';
import { Button, Drawer, Space, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, DescriptionList, PageHeader } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { TenantIncident } from './api';
import { useIncidents } from './queries';
import { CodeLabel } from './components';
import { PRIVACY_NS } from './i18n';

const SEVERITY_COLOURS: Record<string, string> = { LOW: 'default', MEDIUM: 'gold', HIGH: 'orange', CRITICAL: 'red' };

/** The security incidents (personal-data breaches) the platform notified this tenant of (US-SAAS-045). */
export function IncidentsPage() {
  const { t } = useTranslation(PRIVACY_NS);
  const q = useIncidents();
  const [open, setOpen] = useState<TenantIncident | null>(null);
  return (
    <div>
      <PageHeader title={t('incidents.title')} subTitle={t('incidents.subTitle')} />
      <DataTable<TenantIncident>
        rowKey="incidentId"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('incidents.incident'), key: 'title', render: (_, i) => i.summary?.title ?? '—' },
          {
            title: t('incidents.severity'),
            key: 'severity',
            render: (_, i) => <CodeLabel group="severity" code={i.summary?.severity} color={SEVERITY_COLOURS[i.summary?.severity ?? ''] ?? 'default'} />,
          },
          { title: t('field.status'), key: 'status', render: (_, i) => <CodeLabel group="incidentStatus" code={i.summary?.status} color="blue" /> },
          { title: t('incidents.detectedAt'), key: 'detected', render: (_, i) => formatDateTime(i.summary?.detectedAt) || '—' },
          {
            title: t('incidents.notifiedAt'),
            key: 'notified',
            render: (_, i) =>
              i.notifiedAt ? formatDateTime(i.notifiedAt) : <Tag color="gold">{t('incidents.notYetNotified', { due: formatDateTime(i.noticeDueAt) })}</Tag>,
          },
          {
            key: 'open',
            render: (_, i) => (
              <Button size="small" onClick={() => setOpen(i)}>
                {t('incidents.open')}
              </Button>
            ),
          },
        ]}
      />
      <Drawer open={!!open} width={640} title={open?.summary?.title ?? t('incidents.incident')} onClose={() => setOpen(null)} destroyOnHidden>
        {open ? (
          <Space direction="vertical" style={{ width: '100%' }}>
            <DescriptionList
              column={1}
              items={[
                { label: t('incidents.severity'), value: <CodeLabel group="severity" code={open.summary?.severity} /> },
                { label: t('field.status'), value: <CodeLabel group="incidentStatus" code={open.summary?.status} /> },
                { label: t('incidents.dataCategories'), value: (open.summary?.dataCategories ?? []).join(', ') },
                { label: t('incidents.detectedAt'), value: formatDateTime(open.summary?.detectedAt) },
                { label: t('incidents.confirmedAt'), value: formatDateTime(open.summary?.confirmedAt) },
                { label: t('incidents.containedAt'), value: formatDateTime(open.summary?.containedAt) },
                { label: t('incidents.noticeDueAt'), value: formatDateTime(open.noticeDueAt) },
                { label: t('incidents.notifiedAt'), value: formatDateTime(open.notifiedAt) },
                { label: t('incidents.channel'), value: open.noticeChannel },
              ]}
            />
            <Typography.Title level={5}>{t('incidents.noticeText')}</Typography.Title>
            {open.noticeText ? (
              <Typography.Paragraph style={{ whiteSpace: 'pre-wrap' }}>{open.noticeText}</Typography.Paragraph>
            ) : (
              <Typography.Text type="secondary">{t('incidents.noNotice')}</Typography.Text>
            )}
          </Space>
        ) : null}
      </Drawer>
    </div>
  );
}
