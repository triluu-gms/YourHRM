import { Alert, Card, Space, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { CONSOLE_NS } from '../i18n';
import type { ExclusionReason, ExportCoverage } from './api';
import { useExportCoverage } from './queries';

type ExcludedRow = { key: string; table: string; column: string; reason: ExclusionReason; declaredBy: string };

type Row = { key: string; table: string; hasId: boolean; column: string; type: string; piiClass?: string | null; contributor?: string | null };

const shortName = (className?: string | null) => (className ? className.slice(className.lastIndexOf('.') + 1) : null);

/**
 * BR-SAAS-018 / D-dev2-02: which encrypted / pii:P3 columns the module `TenantExportContributor`s supply and which a
 * full tenant export would still leave out, plus contributors that do not match the catalogue. Columns excluded by
 * design (SAAS-P2C-01/02: `*_bidx`, secrets, staging data) are listed apart: they never count as left out.
 */
export function ExportCoverageCard() {
  const { t } = useTranslation(CONSOLE_NS);
  const coverage = useExportCoverage();
  const r: ExportCoverage | undefined = coverage.data;
  const rows: Row[] = (r?.coverage ?? []).flatMap((tbl) =>
    tbl.columns.map((c) => ({ key: `${tbl.table}.${c.name}`, table: tbl.table, hasId: tbl.hasId, column: c.name, type: c.type, piiClass: c.piiClass, contributor: c.contributor })),
  );
  const excluded: ExcludedRow[] = (r?.coverage ?? []).flatMap((tbl) =>
    (tbl.excluded ?? []).map((c) => ({ key: `${tbl.table}.${c.name}`, table: tbl.table, column: c.name, reason: c.reason, declaredBy: c.declaredBy })),
  );
  return (
    <Card size="small" title={t('lifecycle.coverageTitle')} loading={coverage.isLoading}>
      <Space direction="vertical" style={{ width: '100%' }}>
        <Typography.Text type="secondary">{t('lifecycle.coverageHint')}</Typography.Text>
        {coverage.error ? <Alert type="error" showIcon message={String((coverage.error as Error).message ?? coverage.error)} /> : null}
        {r ? (
          r.complete ? (
            <Alert type="success" showIcon message={t('lifecycle.coverageComplete')} />
          ) : (
            <Alert type="warning" showIcon message={t('lifecycle.coverageSummary', { contributed: r.contributedColumns, total: r.protectedColumns, omitted: r.omittedColumns })} />
          )
        ) : null}
        {r && r.problems.length > 0 ? (
          <Alert
            type="error"
            showIcon
            message={t('lifecycle.coverageProblems', { count: r.problems.length })}
            description={
              <ul style={{ margin: 0 }}>
                {r.problems.map((p) => (
                  <li key={`${p.contributor}-${p.table}-${p.column ?? ''}-${p.problem}`}>
                    {shortName(p.contributor)}: {p.table}
                    {p.column ? `.${p.column}` : ''} — {p.problem}
                  </li>
                ))}
              </ul>
            }
          />
        ) : null}
        <Table<Row>
          size="small"
          rowKey="key"
          dataSource={rows}
          pagination={{ pageSize: 20, hideOnSinglePage: true }}
          columns={[
            { title: t('lifecycle.table'), dataIndex: 'table', render: (v: string, row) => (row.hasId ? v : <span>{v} <Tag>{t('lifecycle.noId')}</Tag></span>) },
            { title: t('lifecycle.column'), dataIndex: 'column' },
            { title: t('lifecycle.piiClass'), dataIndex: 'piiClass', render: (v?: string | null, row?: Row) => v ?? row?.type ?? '—' },
            {
              title: t('lifecycle.contributor'),
              dataIndex: 'contributor',
              render: (v?: string | null) => (v ? <Tag color="green">{shortName(v)}</Tag> : <Tag color="orange">{t('lifecycle.omitted')}</Tag>),
            },
          ]}
        />
        {excluded.length > 0 ? (
          <>
            <Typography.Title level={5} style={{ margin: 0 }}>
              {t('lifecycle.excludedTitle', { count: excluded.length })}
            </Typography.Title>
            <Typography.Text type="secondary">{t('lifecycle.excludedHint')}</Typography.Text>
            <Table<ExcludedRow>
              size="small"
              rowKey="key"
              dataSource={excluded}
              pagination={{ pageSize: 20, hideOnSinglePage: true }}
              columns={[
                { title: t('lifecycle.table'), dataIndex: 'table' },
                { title: t('lifecycle.column'), dataIndex: 'column' },
                { title: t('lifecycle.reason'), dataIndex: 'reason', render: (v: ExclusionReason) => <Tag color="blue">{t(`lifecycle.excludedReason.${v}`)}</Tag> },
                {
                  title: t('lifecycle.excludedBy'),
                  dataIndex: 'declaredBy',
                  render: (v: string) => (v === 'platform' ? t('lifecycle.excludedPlatform') : shortName(v)),
                },
              ]}
            />
          </>
        ) : null}
      </Space>
    </Card>
  );
}
