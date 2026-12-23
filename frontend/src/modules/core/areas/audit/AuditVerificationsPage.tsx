import { useState } from 'react';
import { Alert, App, Button, Card, Segmented, Space, Spin, Table, Tag, Typography } from 'antd';
import { SafetyCertificateOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import type { AnchorIssue, ChainBreak, VerificationView } from './api';
import { useVerification, useVerifications, useVerifyChain } from './queries';
import { shortId } from './labels';
import { AUDIT_NS } from './i18n';

type IntactFilter = 'all' | 'intact' | 'broken';

/** Intact / broken badge of a verification report. */
export function IntactTag({ intact }: { intact: boolean }) {
  const { t } = useTranslation(AUDIT_NS);
  return <Tag color={intact ? 'green' : 'red'}>{intact ? t('verification.intact') : t('verification.broken')}</Tag>;
}

/** The sequence range a report covered, e.g. `1 – 1.250`. */
function seqRange(from?: number | null, to?: number | null): string {
  if (from == null && to == null) return '';
  return `${formatNumber(from ?? null)} – ${formatNumber(to ?? null)}`;
}

/** Number of problems a report found: breaks plus anchor and WORM mismatches. */
export function issueCount(v: VerificationView): number {
  return v.breaks.length + v.anchorMismatches.length + v.wormMismatches.length;
}

/**
 * Chain verification reports (BR-CORE-094): the scheduled and on-demand checks of the tamper-evident audit chain -
 * hash links, sequence gaps, daily anchors and their WORM copies. A broken report is what the security officer
 * is notified about; the notification deep-links to {@link AuditVerificationPage}.
 */
export function AuditVerificationsPage() {
  const { t } = useTranslation(AUDIT_NS);
  const fb = useFeedback();
  const { message } = App.useApp();
  const [filter, setFilter] = useState<IntactFilter>('all');
  const intact = filter === 'all' ? undefined : filter === 'intact';
  const list = useVerifications(intact);
  const verify = useVerifyChain();

  const runNow = async () => {
    try {
      const status = await verify.mutateAsync();
      if (status.intact) fb.done(t('verification.verifiedIntact'));
      else message.warning(t('verification.verifiedBroken', { count: status.breaks?.length ?? 0 }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('verification.title')}
        subTitle={t('verification.subtitle')}
        breadcrumb={[{ label: t('page.title'), to: '/core/audit' }, { label: t('verification.title') }]}
        extra={
          <Button
            type="primary"
            icon={<SafetyCertificateOutlined />}
            loading={verify.isPending}
            onClick={() => void runNow()}
          >
            {t('verification.verifyNow')}
          </Button>
        }
      />
      <Space style={{ marginBottom: 12 }}>
        <Segmented<IntactFilter>
          value={filter}
          onChange={setFilter}
          options={[
            { value: 'all', label: t('verification.filter.all') },
            { value: 'intact', label: t('verification.filter.intact') },
            { value: 'broken', label: t('verification.filter.broken') },
          ]}
        />
      </Space>
      <DataTable<VerificationView>
        data={list.data}
        isLoading={list.isLoading}
        error={list.error}
        locale={{ emptyText: t('verification.empty') }}
        columns={[
          {
            title: t('verification.field.startedAt'),
            dataIndex: 'startedAt',
            render: (at: string, v) => (
              <Link to="/core/audit/verifications/$id" params={{ id: v.id }}>
                {formatDateTime(at)}
              </Link>
            ),
          },
          { title: t('verification.field.status'), dataIndex: 'intact', render: (i: boolean) => <IntactTag intact={i} /> },
          {
            title: t('verification.field.trigger'),
            dataIndex: 'trigger',
            render: (x: string) => t(`verification.trigger.${x}`, { defaultValue: x }),
          },
          {
            title: t('verification.field.mode'),
            dataIndex: 'mode',
            render: (x: string) => t(`verification.mode.${x}`, { defaultValue: x }),
          },
          { title: t('verification.field.range'), key: 'range', render: (_, v) => seqRange(v.fromSeq, v.toSeq) },
          {
            title: t('verification.field.issues'),
            key: 'issues',
            render: (_, v) => {
              const n = issueCount(v);
              return n > 0 ? <Tag color="red">{formatNumber(n)}</Tag> : <Typography.Text type="secondary">0</Typography.Text>;
            },
          },
          {
            title: t('verification.field.anchors'),
            key: 'anchors',
            render: (_, v) => `${formatNumber(v.anchorsChecked)} / ${formatNumber(v.wormChecked)}`,
          },
        ]}
      />
    </div>
  );
}

/** One verification report: what was checked and every break or mismatch it found. */
export function AuditVerificationPage({ id }: { id: string }) {
  const { t } = useTranslation(AUDIT_NS);
  const q = useVerification(id);
  const v = q.data;

  return (
    <div>
      <PageHeader
        title={t('verification.detailTitle')}
        subTitle={v ? formatDateTime(v.startedAt) : undefined}
        breadcrumb={[
          { label: t('page.title'), to: '/core/audit' },
          { label: t('verification.title'), to: '/core/audit/verifications' },
          { label: shortId(id) },
        ]}
        extra={v ? <IntactTag intact={v.intact} /> : null}
      />
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {q.isLoading ? <Spin /> : null}
      {v ? (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          {v.intact ? (
            <Alert type="success" showIcon message={t('verification.intactHint')} />
          ) : (
            <Alert type="error" showIcon message={t('verification.brokenHint')} />
          )}
          <DescriptionList
            items={[
              { label: t('verification.field.trigger'), value: t(`verification.trigger.${v.trigger}`, { defaultValue: v.trigger }) },
              { label: t('verification.field.mode'), value: t(`verification.mode.${v.mode}`, { defaultValue: v.mode }) },
              { label: t('verification.field.startedAt'), value: formatDateTime(v.startedAt) },
              { label: t('verification.field.finishedAt'), value: formatDateTime(v.finishedAt) },
              { label: t('verification.field.range'), value: seqRange(v.fromSeq, v.toSeq) },
              { label: t('verification.field.lastSealedSeq'), value: formatNumber(v.lastSealedSeq ?? null) },
              { label: t('verification.field.unsealedCount'), value: formatNumber(v.unsealedCount ?? null) },
              { label: t('verification.field.anchorsChecked'), value: formatNumber(v.anchorsChecked) },
              { label: t('verification.field.wormChecked'), value: formatNumber(v.wormChecked) },
              {
                label: t('verification.field.requestedBy'),
                value: v.requestedBy ? <span title={v.requestedBy}>{shortId(v.requestedBy)}</span> : t('verification.system'),
              },
            ]}
          />
          <Card size="small" title={t('verification.breaksTitle', { count: v.breaks.length })}>
            <Table<ChainBreak>
              size="small"
              rowKey={(b) => `${b.kind}-${b.seq}`}
              pagination={false}
              dataSource={v.breaks}
              locale={{ emptyText: t('verification.noBreaks') }}
              columns={[
                { title: t('verification.field.seq'), dataIndex: 'seq', render: (n: number) => formatNumber(n) },
                {
                  title: t('verification.field.toSeq'),
                  dataIndex: 'toSeq',
                  render: (n?: number | null) => formatNumber(n ?? null),
                },
                {
                  title: t('verification.field.kind'),
                  dataIndex: 'kind',
                  render: (k: string) => <Tag color="red">{t(`verification.breakKind.${k}`, { defaultValue: k })}</Tag>,
                },
                {
                  title: t('verification.field.meaning'),
                  dataIndex: 'kind',
                  key: 'meaning',
                  render: (k: string) => t(`verification.breakHint.${k}`, { defaultValue: '' }),
                },
              ]}
            />
          </Card>
          <IssueTable title={t('verification.anchorTitle', { count: v.anchorMismatches.length })} rows={v.anchorMismatches} />
          <IssueTable title={t('verification.wormTitle', { count: v.wormMismatches.length })} rows={v.wormMismatches} />
        </Space>
      ) : null}
    </div>
  );
}

function IssueTable({ title, rows }: { title: string; rows: AnchorIssue[] }) {
  const { t } = useTranslation(AUDIT_NS);
  return (
    <Card size="small" title={title}>
      <Table<AnchorIssue>
        size="small"
        rowKey={(r) => `${r.date}-${r.reason}`}
        pagination={false}
        dataSource={rows}
        locale={{ emptyText: t('verification.noMismatches') }}
        columns={[
          { title: t('verification.field.date'), dataIndex: 'date', render: (d: string) => formatDate(d) },
          { title: t('verification.field.lastSeq'), dataIndex: 'lastSeq', render: (n: number) => formatNumber(n) },
          {
            title: t('verification.field.reason'),
            dataIndex: 'reason',
            render: (r: string) => <Tag color="red">{t(`verification.reason.${r}`, { defaultValue: r })}</Tag>,
          },
        ]}
      />
    </Card>
  );
}
