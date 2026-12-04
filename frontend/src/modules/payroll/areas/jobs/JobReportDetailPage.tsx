import { Alert, Card, Descriptions, Empty, Skeleton, Space, Tag, Typography } from 'antd';
import dayjs from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader, ProblemAlert, StatusTag } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { legalEntityLabel, useLegalEntities } from '../../common/lookups';
import type { ArchiveItem, HoldIncident, JobReport, JobStep, RetentionItem } from './api';
import { useJobReport } from './queries';
import { NS, OutcomeTag, TriggerLabel } from './components';

/** One report of the payroll nightly job: the outcome, then each step with its drifts or items. */
export function JobReportDetailPage({ reportId }: { reportId: UUID }) {
  const { t } = useTranslation(NS);
  const q = useJobReport(reportId);
  const back = [{ label: t('detail.back'), to: '/payroll/jobs' }];

  if (q.isLoading) return <Skeleton active />;
  if (q.error || !q.data) {
    return (
      <div>
        <PageHeader title={t('detail.back')} breadcrumb={back} />
        {q.error ? <ProblemAlert error={q.error} /> : <Empty description={t('detail.notFound')} />}
      </div>
    );
  }
  const r = q.data;
  return (
    <div>
      <PageHeader
        title={t('detail.title', { date: formatDate(r.runOn) })}
        breadcrumb={back}
        extra={<OutcomeTag outcome={r.outcome} />}
      />
      <OutcomeAlert report={r} />
      <Descriptions size="small" bordered column={{ xs: 1, md: 4 }} style={{ marginBottom: 16 }}>
        <Descriptions.Item label={t('list.trigger')}>
          <TriggerLabel trigger={r.triggerType} />
        </Descriptions.Item>
        <Descriptions.Item label={t('detail.startedAt')}>{formatDateTime(r.startedAt)}</Descriptions.Item>
        <Descriptions.Item label={t('detail.finishedAt')}>{formatDateTime(r.finishedAt)}</Descriptions.Item>
        <Descriptions.Item label={t('list.incidents')}>{r.incidentCount}</Descriptions.Item>
      </Descriptions>
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        {r.steps.map((s) => (
          <StepCard key={s.step} step={s} />
        ))}
      </Space>
    </div>
  );
}

function OutcomeAlert({ report }: { report: JobReport }) {
  const { t } = useTranslation(NS);
  if (report.outcome === 'FAILED')
    return <Alert type="error" showIcon style={{ marginBottom: 16 }} message={t('detail.failedAlert')} />;
  if (report.outcome === 'INCIDENTS')
    return (
      <Alert
        type="warning"
        showIcon
        style={{ marginBottom: 16 }}
        message={t('detail.incidentsAlert', { count: report.incidentCount })}
      />
    );
  return <Alert type="success" showIcon style={{ marginBottom: 16 }} message={t('detail.okAlert')} />;
}

function StepCard({ step }: { step: JobStep }) {
  const { t } = useTranslation(NS);
  return (
    <Card title={t(`step.${step.step}.title`, { defaultValue: step.step })} data-testid={`step-${step.step}`}>
      <Typography.Paragraph type="secondary">
        {t(`step.${step.step}.hint`, { defaultValue: '' })}
      </Typography.Paragraph>
      {step.failures.length ? (
        <Alert
          type="error"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('detail.failures')}
          description={
            <ul style={{ margin: 0, paddingLeft: 20 }}>
              {step.failures.map((f) => (
                <li key={f}>{f}</li>
              ))}
            </ul>
          }
        />
      ) : null}
      {step.step === 'HOLD_RECONCILIATION' ? <Incidents incidents={step.incidents} /> : null}
      {step.step === 'RESULT_ARCHIVE' ? <Archive items={step.items as unknown as ArchiveItem[]} /> : null}
      {step.step === 'RETENTION_REVIEW' ? (
        <Retention items={step.items as unknown as RetentionItem[]} />
      ) : null}
    </Card>
  );
}

function Incidents({ incidents }: { incidents: HoldIncident[] }) {
  const { t } = useTranslation(NS);
  if (!incidents.length) return <Typography.Text>{t('step.HOLD_RECONCILIATION.empty')}</Typography.Text>;
  return (
    <DataTable<HoldIncident & { key: number }>
      rowKey="key"
      data={incidents.map((i, key) => ({ ...i, key }))}
      columns={[
        {
          title: t('incident.code'),
          dataIndex: 'code',
          render: (c: string) => (
            <Space direction="vertical" size={0}>
              <span>{t(`incident.${c}`, { defaultValue: c })}</span>
              <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                {c}
              </Typography.Text>
            </Space>
          ),
        },
        {
          title: t('incident.run'),
          dataIndex: 'runNo',
          render: (no: string | null, i) => no ?? i.runId ?? '',
        },
        {
          title: t('incident.runStatus'),
          dataIndex: 'runStatus',
          render: (s: string | null) => <StatusTag status={s} />,
        },
        { title: t('incident.version'), dataIndex: 'resultVersion', align: 'right' },
        {
          title: t('incident.employment'),
          dataIndex: 'employmentId',
          render: (id: string | null) =>
            id ? <Typography.Text code>{id.slice(-12)}</Typography.Text> : null,
        },
        { title: t('incident.detail'), dataIndex: 'detail' },
      ]}
    />
  );
}

function Archive({ items }: { items: ArchiveItem[] }) {
  const { t } = useTranslation(NS);
  const a = items[0];
  if (!a) return null;
  return (
    <Descriptions size="small" bordered column={{ xs: 1, md: 3 }}>
      <Descriptions.Item label={t('step.RESULT_ARCHIVE.beforeMonth')}>
        {dayjs(a.beforeMonth).format('MM/YYYY')}
      </Descriptions.Item>
      <Descriptions.Item label={t('step.RESULT_ARCHIVE.runs')}>{formatNumber(a.runs)}</Descriptions.Item>
      <Descriptions.Item label={t('step.RESULT_ARCHIVE.employees')}>
        {formatNumber(a.employees)}
      </Descriptions.Item>
    </Descriptions>
  );
}

function Retention({ items }: { items: RetentionItem[] }) {
  const { t, i18n } = useTranslation(NS);
  const les = useLegalEntities();
  if (!items.length) return <Typography.Text>{t('step.RETENTION_REVIEW.empty')}</Typography.Text>;
  const leName = (id: UUID) =>
    legalEntityLabel(
      les.data?.find((le) => le.id === id),
      i18n.language,
    ) || id;
  return (
    <DataTable<RetentionItem & { key: string }>
      rowKey="key"
      data={items.map((i) => ({ ...i, key: `${i.legalEntityId}-${i.category}` }))}
      columns={[
        {
          title: t('step.RETENTION_REVIEW.legalEntity'),
          dataIndex: 'legalEntityId',
          render: (id: UUID) => leName(id),
        },
        {
          title: t('step.RETENTION_REVIEW.category'),
          dataIndex: 'category',
          render: (c: string) => t(`category.${c}`, { defaultValue: c }),
        },
        {
          title: t('step.RETENTION_REVIEW.status'),
          dataIndex: 'code',
          render: (c: RetentionItem['code']) =>
            c === 'RETENTION_ENDED' ? (
              <Tag color="orange">{t('step.RETENTION_REVIEW.ENDED')}</Tag>
            ) : (
              <Tag>{t('step.RETENTION_REVIEW.UNRESOLVED')}</Tag>
            ),
        },
        { title: t('step.RETENTION_REVIEW.years'), dataIndex: 'years', align: 'right' },
        {
          title: t('step.RETENTION_REVIEW.records'),
          dataIndex: 'records',
          align: 'right',
          render: (n: number | null) => (n == null ? '' : formatNumber(n)),
        },
        {
          title: t('step.RETENTION_REVIEW.oldestAnchor'),
          dataIndex: 'oldestAnchor',
          render: (d: string | null) => formatDate(d),
        },
      ]}
    />
  );
}
