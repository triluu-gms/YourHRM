import { useState } from 'react';
import { Alert, App, Button, Card, Select, Space, Tag, Tooltip, Typography } from 'antd';
import { CalendarOutlined, LockOutlined, PlayCircleOutlined, UnlockOutlined, WarningOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader, useFeedback } from '@/shared/components';
import { formatDate, formatNumber } from '@/shared/format';
import type { DueDocument, RetentionClassPolicy, RetentionRunResult } from './api';
import { useDueDocuments, useRetentionClassPolicies, useRunRetention } from './queries';
import { LegalHoldModal, RetentionAnchorModal } from './RetentionActions';
import { DOCUMENTS_NS } from './i18n';

const WITHIN = [30, 90, 180, 365] as const;

/**
 * Document retention (BR-CORE-104): per retention class, the period from the legal parameter pack and how many
 * documents it holds, is due or on hold; the documents due within a window, with legal hold and anchor-date
 * actions; and an on-demand run of the archive / purge job. A class without a period is kept, never purged.
 * Purging is irreversible, so the run asks for confirmation first.
 */
export function DocumentRetentionPage() {
  const { t } = useTranslation(DOCUMENTS_NS);
  const fb = useFeedback();
  const { modal } = App.useApp();
  const [withinDays, setWithinDays] = useState<number>(90);
  const policies = useRetentionClassPolicies();
  const due = useDueDocuments(withinDays);
  const run = useRunRetention();
  const [holding, setHolding] = useState<DueDocument | null>(null);
  const [anchoring, setAnchoring] = useState<DueDocument | null>(null);
  const [result, setResult] = useState<RetentionRunResult | null>(null);
  const classLabel = (c: string) => t(`retentionClass.${c}`, { defaultValue: c });
  const unresolved = (policies.data ?? []).filter((p) => !p.resolved);
  /** A period in months as years (and months), e.g. 150 → "12 năm 6 tháng". */
  const months = (m: number) => {
    const y = Math.floor(m / 12);
    const rest = m % 12;
    return [y > 0 ? t('retention.years', { count: y }) : null, rest > 0 ? t('retention.months', { count: rest }) : null]
      .filter(Boolean)
      .join(' ');
  };

  const confirmRun = () =>
    modal.confirm({
      title: t('retention.runConfirmTitle'),
      content: t('retention.runConfirm'),
      okText: t('retention.runOk'),
      okButtonProps: { danger: true },
      cancelText: t('retention.cancel'),
      onOk: async () => {
        try {
          setResult(await run.mutateAsync());
        } catch (e) {
          fb.failed(e);
        }
      },
    });

  return (
    <div>
      <PageHeader
        title={t('retention.title')}
        subTitle={t('retention.subtitle')}
        breadcrumb={[{ label: t('library.title'), to: '/core/documents' }, { label: t('retention.title') }]}
        extra={
          <Button danger icon={<PlayCircleOutlined />} loading={run.isPending} onClick={confirmRun}>
            {t('retention.run')}
          </Button>
        }
      />
      {result ? (
        <Alert
          type={result.failed > 0 ? 'warning' : 'success'}
          showIcon
          closable
          onClose={() => setResult(null)}
          style={{ marginBottom: 12 }}
          message={t('retention.runResult', {
            archived: result.archived,
            purged: result.purged,
            failed: result.failed,
            heldBack: result.heldBack,
            dueDatesChanged: result.dueDatesChanged,
          })}
        />
      ) : null}
      {unresolved.length > 0 ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('retention.unresolvedTitle')}
          description={unresolved.map((p) => classLabel(p.retentionClass)).join(', ')}
        />
      ) : null}
      <Card size="small" title={t('retention.policiesTitle')} style={{ marginBottom: 16 }}>
        <DataTable<RetentionClassPolicy>
          rowKey="retentionClass"
          data={policies.data}
          isLoading={policies.isLoading}
          error={policies.error}
          columns={[
            { title: t('retention.field.class'), dataIndex: 'retentionClass', render: (c: string) => classLabel(c) },
            {
              title: t('retention.field.period'),
              key: 'years',
              render: (_, p) =>
                p.resolved && p.years != null ? (
                  <Space size={4} wrap>
                    {p.source === 'TENANT_OVERRIDE' && p.retentionMonths != null ? (
                      <Tooltip title={t('retention.overrideHint', { floor: t('retention.years', { count: p.years }) })}>
                        <span>
                          {months(p.retentionMonths)} <Tag color="blue">{t('retention.tenantOverride')}</Tag>
                        </span>
                      </Tooltip>
                    ) : (
                      <Tooltip title={p.paramKey}>
                        <span>{t('retention.years', { count: p.years })}</span>
                      </Tooltip>
                    )}
                    {p.overrideIgnored && p.overrideMonths != null ? (
                      <Tooltip title={t('retention.overrideIgnoredHint', { period: months(p.overrideMonths) })}>
                        <Tag color="orange" icon={<WarningOutlined />}>
                          {t('retention.overrideIgnored')}
                        </Tag>
                      </Tooltip>
                    ) : null}
                  </Space>
                ) : (
                  <Tooltip title={t('retention.unresolvedHint')}>
                    <Tag color="orange" icon={<WarningOutlined />}>
                      {t('retention.kept')}
                    </Tag>
                  </Tooltip>
                ),
            },
            {
              title: t('retention.field.anchor'),
              dataIndex: 'anchor',
              render: (a: string) => t(`retention.anchor.${a}`, { defaultValue: a }),
            },
            { title: t('retention.field.documents'), dataIndex: 'documents', render: (n: number) => formatNumber(n) },
            { title: t('retention.field.due'), dataIndex: 'due', render: (n: number) => (n > 0 ? <Tag color="gold">{formatNumber(n)}</Tag> : 0) },
            { title: t('retention.field.onHold'), dataIndex: 'onHold', render: (n: number) => (n > 0 ? <Tag color="purple">{formatNumber(n)}</Tag> : 0) },
          ]}
        />
      </Card>
      <Card
        size="small"
        title={t('retention.dueTitle')}
        extra={
          <Space>
            <Typography.Text type="secondary">{t('retention.within')}</Typography.Text>
            <Select<number>
              aria-label={t('retention.within')}
              value={withinDays}
              onChange={setWithinDays}
              style={{ width: 130 }}
              options={WITHIN.map((d) => ({ value: d, label: t('retention.days', { count: d }) }))}
            />
          </Space>
        }
      >
        <DataTable<DueDocument>
          data={due.data}
          isLoading={due.isLoading}
          error={due.error}
          locale={{ emptyText: t('retention.noDue') }}
          columns={[
            {
              title: t('retention.field.document'),
              dataIndex: 'title',
              render: (title: string, d) => (
                <Space direction="vertical" size={0}>
                  <span>{title}</span>
                  <Typography.Text type="secondary" style={{ fontFamily: 'monospace' }}>
                    {d.documentTypeCode}
                  </Typography.Text>
                </Space>
              ),
            },
            { title: t('retention.field.class'), dataIndex: 'retentionClass', render: (c: string) => classLabel(c) },
            { title: t('retention.field.anchorDate'), dataIndex: 'anchorDate', render: (d?: string | null) => formatDate(d) || '—' },
            { title: t('retention.field.dueAt'), dataIndex: 'dueAt', render: (d?: string | null) => formatDate(d) || '—' },
            {
              title: t('retention.field.status'),
              key: 'status',
              render: (_, d) => (
                <Space size={4}>
                  <Tag>{t(`documentStatus.${d.status}`, { defaultValue: d.status })}</Tag>
                  {d.legalHold ? (
                    <Tag color="purple" icon={<LockOutlined />}>
                      {t('retention.onHold')}
                    </Tag>
                  ) : null}
                </Space>
              ),
            },
            {
              key: 'actions',
              render: (_, d) => (
                <Space size={4}>
                  <Button
                    size="small"
                    icon={d.legalHold ? <UnlockOutlined /> : <LockOutlined />}
                    onClick={() => setHolding(d)}
                    aria-label={(d.legalHold ? t('retention.releaseHoldLabel') : t('retention.placeHoldLabel')) + ` ${d.title}`}
                  >
                    {d.legalHold ? t('retention.releaseHold') : t('retention.placeHold')}
                  </Button>
                  <Button
                    size="small"
                    icon={<CalendarOutlined />}
                    onClick={() => setAnchoring(d)}
                    aria-label={`${t('retention.setAnchor')} ${d.title}`}
                  >
                    {t('retention.setAnchor')}
                  </Button>
                </Space>
              ),
            },
          ]}
        />
      </Card>
      {holding ? (
        <LegalHoldModal documentId={holding.id} title={holding.title} onHold={holding.legalHold} onClose={() => setHolding(null)} />
      ) : null}
      {anchoring ? (
        <RetentionAnchorModal
          documentId={anchoring.id}
          title={anchoring.title}
          anchorDate={anchoring.anchorDate}
          onClose={() => setAnchoring(null)}
        />
      ) : null}
    </div>
  );
}
