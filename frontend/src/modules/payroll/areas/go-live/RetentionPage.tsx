import { useState } from 'react';
import { Alert, Card, DatePicker, Space, Tag, Tooltip, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { AsOfPicker, ConfirmButton, DataTable, PageHeader, ProblemAlert } from '@/shared/components';
import { ISO_DATE, today } from '@/shared/format';
import { LegalEntitySelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { ARCHIVE_AFTER_MONTHS, type ArchiveResult, type RetentionPolicy } from './api';
import { useArchive, useRetentionPolicies } from './queries';
import { GOLIVE_NS } from './i18n';

/** Retention classes of payroll records and the manual archiving of old result lines (US-PAY-113, BR-PAY-123). */
export function RetentionPage() {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const en = i18n.language.startsWith('en');
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>();
  const [asOf, setAsOf] = useState(today());
  const q = useRetentionPolicies({ legalEntityId, asOf });
  return (
    <div>
      <PageHeader title={t('retention.title')} subTitle={t('retention.subTitle')} />
      <Space wrap style={{ marginBottom: 12 }}>
        <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 280 }} value={legalEntityId} onChange={setLegalEntityId} />
        <AsOfPicker value={asOf} onChange={setAsOf} />
      </Space>
      <DataTable<RetentionPolicy>
        rowKey="category"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          {
            title: t('retention.category'),
            dataIndex: 'category',
            // the category and parameter codes stay in the tooltips for support
            render: (c: string, p) => <span title={c}>{(en ? p.descriptionEn : p.descriptionVi) || c}</span>,
          },
          {
            title: t('retention.paramKey'),
            dataIndex: 'paramKey',
            render: (k: string) => <span title={k}>{t(`retention.param.${k.replace(/^RETENTION\./, '')}`, { defaultValue: k })}</span>,
          },
          {
            title: t('retention.years'),
            dataIndex: 'years',
            render: (y: number | null | undefined, p) =>
              p.resolved && y != null ? (
                t('retention.yearsValue', { count: y })
              ) : (
                <Tooltip title={t('retention.unresolvedHint')}>
                  <Tag color="orange">{t('retention.unresolved')}</Tag>
                </Tooltip>
              ),
          },
          { title: t('retention.anchor'), dataIndex: 'anchor', render: (a: string) => t(`retention.anchorValue.${a}`, { defaultValue: a }) },
          { title: t('retention.action'), dataIndex: 'action', render: (a: string) => <Tag>{t(`retention.actionValue.${a}`, { defaultValue: a })}</Tag> },
          {
            title: t('retention.archiveAfter'),
            dataIndex: 'archiveAfterMonths',
            render: (m?: number | null) => (m == null ? '—' : t('retention.archiveAfterValue', { count: m })),
          },
        ]}
      />
      <PermissionGate anyOf={P.RETENTION_ARCHIVE}>
        <ArchiveCard />
      </PermissionGate>
    </div>
  );
}

/** The latest month that may be archived: hot result lines are kept {@link ARCHIVE_AFTER_MONTHS} months. */
export const latestArchivable = () => dayjs().startOf('month').subtract(ARCHIVE_AFTER_MONTHS, 'month');

function ArchiveCard() {
  const { t } = useTranslation(GOLIVE_NS);
  const archive = useArchive();
  const [month, setMonth] = useState<Dayjs>(latestArchivable());
  const [result, setResult] = useState<ArchiveResult | null>(null);
  const latest = latestArchivable();
  const run = async () => {
    setResult(null);
    try {
      setResult(await archive.mutateAsync(month.format(ISO_DATE) as ISODate));
    } catch {
      // shown below
    }
  };
  return (
    <Card size="small" title={t('retention.archiveTitle')} style={{ marginTop: 16 }}>
      <Typography.Paragraph type="secondary">{t('retention.archiveHint', { months: ARCHIVE_AFTER_MONTHS })}</Typography.Paragraph>
      <Space wrap>
        <DatePicker
          picker="month"
          format="MM/YYYY"
          aria-label={t('retention.archiveBefore')}
          placeholder={t('retention.archiveBefore')}
          allowClear={false}
          value={month}
          disabledDate={(d) => d.isAfter(latest, 'month')}
          onChange={(d) => d && setMonth(d.startOf('month'))}
        />
        <ConfirmButton danger loading={archive.isPending} title={t('retention.archiveConfirm', { month: month.format('MM/YYYY') })} onConfirm={run}>
          {t('retention.archive')}
        </ConfirmButton>
      </Space>
      {archive.error ? <ProblemAlert error={archive.error} style={{ marginTop: 12 }} /> : null}
      {result ? (
        <Alert type="success" showIcon style={{ marginTop: 12 }} message={t('retention.archived', { runs: result.runs, employees: result.employees })} />
      ) : null}
    </Card>
  );
}
