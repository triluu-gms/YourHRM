import { Button, Space, Tag, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import type { BackgroundExport } from './api';
import { useExportLink, useMyExports } from './queries';
import { FILES_NS } from './i18n';

export const BACKGROUND_COLOURS: Record<string, string> = {
  QUEUED: 'gold',
  RUNNING: 'blue',
  READY: 'green',
  FAILED: 'red',
  EXPIRED: 'default',
};

/**
 * "My exports" (BR-SAAS-053): the caller's own background and scheduled exports, newest first, refreshed while one is
 * queued or running. A ready file is downloaded through a short-lived signed link (counted and audited); files expire
 * after 7 days. The notification "report ready" links here.
 */
export function BackgroundExportsPage() {
  const { t } = useTranslation(FILES_NS);
  const fb = useFeedback();
  const q = useMyExports();
  const link = useExportLink();

  const download = async (e: BackgroundExport) => {
    try {
      const l = await link.mutateAsync(e.id);
      window.open(l.url, '_blank', 'noopener');
    } catch (err) {
      fb.failed(err);
    }
  };

  return (
    <div>
      <PageHeader title={t('exports.title')} subTitle={t('exports.subTitle')} />
      {q.error ? <ProblemAlert error={q.error} style={{ marginBottom: 12 }} /> : null}
      <DataTable<BackgroundExport>
        data={q.data}
        isLoading={q.isLoading}
        columns={[
          { title: t('exports.requestedAt'), dataIndex: 'requestedAt', render: (v: string) => formatDateTime(v) },
          { title: t('exports.report'), dataIndex: 'reportCode' },
          { title: t('report.format'), dataIndex: 'format', render: (f: string) => t(`format.${f}`, { defaultValue: f }) },
          {
            title: t('exports.status'),
            dataIndex: 'status',
            render: (s: string, e) => (
              <Space direction="vertical" size={0}>
                <Space size={4}>
                  <Tag color={BACKGROUND_COLOURS[s] ?? 'default'}>{t(`exports.statusValue.${s}`, { defaultValue: s })}</Tag>
                  {e.scheduleId ? <Tag>{t('exports.scheduled')}</Tag> : null}
                </Space>
                {s === 'FAILED' ? (
                  <Typography.Text type="danger">{t(`exports.error.${e.errorCode ?? ''}`, { defaultValue: e.error ?? e.errorCode ?? '' })}</Typography.Text>
                ) : null}
              </Space>
            ),
          },
          { title: t('exports.rows'), dataIndex: 'rowCount', render: (n?: number | null) => (n == null ? '' : formatNumber(n)) },
          { title: t('exports.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => formatDateTime(v) },
          {
            key: 'actions',
            render: (_, e) =>
              e.status === 'READY' ? (
                <Button size="small" icon={<DownloadOutlined />} onClick={() => void download(e)}>
                  {t('exports.download')}
                </Button>
              ) : null,
          },
        ]}
      />
    </div>
  );
}
