import { Alert, Button, Card, Space, Spin, Table, Tag, Typography } from 'antd';
import { CheckOutlined, WarningOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import {
  CHANGE_TYPES,
  needsAttention,
  type ReleaseChange,
  type ReleaseNotice,
  type RetiredReference,
} from './api';
import { useAcknowledgeRelease, useReleaseNotice, useReleaseNotices } from './queries';
import { MASTER_DATA_NS } from './i18n';

const CHANGE_COLOURS: Record<string, string> = { ADDED: 'green', CHANGED: 'blue', RETIRED: 'red' };

function ChangeCounts({ counts }: { counts: ReleaseNotice['changeCounts'] }) {
  const { t } = useTranslation(MASTER_DATA_NS);
  return (
    <Space size={[4, 4]} wrap>
      {CHANGE_TYPES.filter((c) => (counts[c] ?? 0) > 0).map((c) => (
        <Tag key={c} color={CHANGE_COLOURS[c]}>
          {t(`notice.changeType.${c}`)}: {formatNumber(counts[c] ?? 0)}
        </Tag>
      ))}
    </Space>
  );
}

function Datasets({ datasets }: { datasets: string[] }) {
  const { t } = useTranslation(MASTER_DATA_NS);
  return <>{datasets.map((d) => t(`notice.dataset.${d}`, { defaultValue: d })).join(', ')}</>;
}

/** Acknowledged / to review / nothing to do. */
function NoticeStatus({ r }: { r: ReleaseNotice }) {
  const { t } = useTranslation(MASTER_DATA_NS);
  if (r.acknowledgedAt) return <Tag color="green">{t('notice.acknowledged')}</Tag>;
  if (needsAttention(r))
    return (
      <Tag color="red" icon={<WarningOutlined />}>
        {t('notice.needsAttention')}
      </Tag>
    );
  return <Tag color="gold">{t('notice.notAcknowledged')}</Tag>;
}

/**
 * Master-data release notices (BR-CORE-087): every global release the platform distributed, with what it added,
 * changed or retired and how many of this company's records still use a retired value. Unacknowledged releases
 * with such references are highlighted; the release notification deep-links to {@link ReleaseNoticePage}.
 */
export function ReleaseNoticesPage() {
  const { t } = useTranslation(MASTER_DATA_NS);
  const list = useReleaseNotices();
  const attention = (list.data ?? []).filter(needsAttention).length;
  return (
    <div>
      <PageHeader
        title={t('notice.title')}
        subTitle={t('notice.subtitle')}
        breadcrumb={[{ label: t('page.title'), to: '/core/master-data' }, { label: t('notice.title') }]}
      />
      {attention > 0 ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('notice.attentionBanner', { count: attention })} />
      ) : null}
      <DataTable<ReleaseNotice>
        rowKey="releaseNo"
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('notice.empty') }}
        onRow={(r) => (needsAttention(r) ? { style: { background: '#fff7e6' } } : {})}
        columns={[
          {
            title: t('notice.field.releaseNo'),
            dataIndex: 'releaseNo',
            render: (n: number) => (
              <Link to="/core/master-data/releases/$releaseNo" params={{ releaseNo: String(n) }}>
                #{n}
              </Link>
            ),
          },
          { title: t('notice.field.title'), dataIndex: 'title' },
          { title: t('notice.field.datasets'), dataIndex: 'datasets', render: (d: string[]) => <Datasets datasets={d} /> },
          { title: t('notice.field.effectiveDate'), dataIndex: 'effectiveDate', render: (d?: string | null) => formatDate(d) },
          {
            title: t('notice.field.changes'),
            dataIndex: 'changeCounts',
            render: (c: ReleaseNotice['changeCounts']) => <ChangeCounts counts={c} />,
          },
          {
            title: t('notice.field.retiredReferences'),
            dataIndex: 'retiredReferenceCount',
            render: (n: number | null) =>
              n == null ? '—' : n > 0 ? <Tag color="red">{formatNumber(n)}</Tag> : formatNumber(n),
          },
          { title: t('notice.field.status'), key: 'status', render: (_, r) => <NoticeStatus r={r} /> },
        ]}
      />
    </div>
  );
}

/** One release: its changes, the company's records still on retired values, and the acknowledge action. */
export function ReleaseNoticePage({ releaseNo }: { releaseNo: string }) {
  const { t } = useTranslation(MASTER_DATA_NS);
  const fb = useFeedback();
  const q = useReleaseNotice(releaseNo);
  const ack = useAcknowledgeRelease();
  const d = q.data;
  const r = d?.release;

  const acknowledge = async () => {
    try {
      await ack.mutateAsync(releaseNo);
      fb.done(t('notice.acknowledgedDone'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={r ? `#${r.releaseNo} ${r.title ?? ''}` : t('notice.detailTitle', { releaseNo })}
        breadcrumb={[
          { label: t('page.title'), to: '/core/master-data' },
          { label: t('notice.title'), to: '/core/master-data/releases' },
          { label: `#${releaseNo}` },
        ]}
        extra={
          r && !r.acknowledgedAt ? (
            <Button type="primary" icon={<CheckOutlined />} loading={ack.isPending} onClick={() => void acknowledge()}>
              {t('notice.acknowledge')}
            </Button>
          ) : null
        }
      />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {q.isLoading ? <Spin /> : null}
      {d && r ? (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {needsAttention(r) ? (
            <Alert type="warning" showIcon message={t('notice.referencesHint', { count: r.retiredReferenceCount ?? 0 })} />
          ) : null}
          <DescriptionList
            items={[
              { label: t('notice.field.datasets'), value: <Datasets datasets={r.datasets} /> },
              { label: t('notice.field.effectiveDate'), value: formatDate(r.effectiveDate) },
              { label: t('notice.field.publishedAt'), value: formatDateTime(r.publishedAt) },
              { label: t('notice.field.notifiedAt'), value: formatDateTime(r.notifiedAt) },
              { label: t('notice.field.acknowledgedAt'), value: formatDateTime(r.acknowledgedAt) },
              { label: t('notice.field.status'), value: <NoticeStatus r={r} /> },
              { label: t('notice.field.changes'), value: <ChangeCounts counts={r.changeCounts} />, span: 3 },
            ]}
          />
          <Card size="small" title={t('notice.referencesTitle', { count: d.retiredReferences.length })}>
            <Table<RetiredReference>
              size="small"
              rowKey={(x) => `${x.module}-${x.entity}-${x.recordId}-${x.dataset}-${x.code}`}
              pagination={false}
              dataSource={d.retiredReferences}
              locale={{ emptyText: t('notice.noReferences') }}
              columns={[
                { title: t('notice.field.module'), dataIndex: 'module' },
                { title: t('notice.field.entity'), dataIndex: 'entity', render: (s: string) => <code>{s}</code> },
                {
                  title: t('notice.field.record'),
                  key: 'record',
                  render: (_, x) => <span title={x.recordId}>{x.label ?? x.recordId}</span>,
                },
                { title: t('notice.field.dataset'), dataIndex: 'dataset', render: (s: string) => t(`notice.dataset.${s}`, { defaultValue: s }) },
                { title: t('notice.field.retiredCode'), dataIndex: 'code', render: (s: string) => <Tag color="red">{s}</Tag> },
                {
                  title: t('notice.field.replacedBy'),
                  dataIndex: 'replacedBy',
                  render: (s?: string | null) => (s ? <Tag color="green">{s}</Tag> : <Typography.Text type="secondary">{t('notice.noSuccessor')}</Typography.Text>),
                },
              ]}
            />
          </Card>
          <Card size="small" title={t('notice.changesTitle', { count: d.changes.length })}>
            <Table<ReleaseChange>
              size="small"
              rowKey={(x) => `${x.dataset}-${x.itemCode}-${x.changeType}`}
              pagination={d.changes.length > 50 ? { pageSize: 50 } : false}
              dataSource={d.changes}
              locale={{ emptyText: t('notice.noChanges') }}
              columns={[
                { title: t('notice.field.dataset'), dataIndex: 'dataset', render: (s: string) => t(`notice.dataset.${s}`, { defaultValue: s }) },
                { title: t('notice.field.itemCode'), dataIndex: 'itemCode', render: (s: string) => <code>{s}</code> },
                { title: t('notice.field.label'), dataIndex: 'label' },
                {
                  title: t('notice.field.changeType'),
                  dataIndex: 'changeType',
                  render: (c: string) => <Tag color={CHANGE_COLOURS[c]}>{t(`notice.changeType.${c}`, { defaultValue: c })}</Tag>,
                },
                { title: t('notice.field.replacedBy'), dataIndex: 'replacedBy', render: (s?: string | null) => s ?? '' },
              ]}
            />
          </Card>
        </Space>
      ) : null}
    </div>
  );
}
