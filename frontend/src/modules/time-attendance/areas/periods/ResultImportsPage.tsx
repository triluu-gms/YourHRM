import { Card, Empty, Select, Skeleton } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { http, type ISOInstant, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import type { PublishedPeriod } from './api';
import { useImportJob, usePublishImport } from './queries';
import { AreaStatusTag, NS } from './components';

interface ImportJobRow {
  id: UUID;
  status: string;
  rowCount: number;
  createdAt: ISOInstant;
}

/** Core's `ATT_RESULT_IMPORT` jobs, newest first, so the user picks one by time and size instead of typing its id. */
function useResultImportJobs() {
  return useQuery({
    queryKey: ['att', 'periods', 'result-import-jobs'],
    queryFn: () => http.get<ImportJobRow[]>('/core/imports/jobs', { params: { importType: 'ATT_RESULT_IMPORT' } }),
    staleTime: 30_000,
  });
}

/**
 * `/attendance/result-imports?jobId=…`: the T&A side of an `ATT_RESULT_IMPORT` job (US-ATT-019) — staged and
 * published lines, the periods it published, and a repeat of the publish once Core has committed the job.
 */
export function ResultImportsPage({ jobId, onJobChange }: { jobId?: UUID; onJobChange: (jobId: UUID | undefined) => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const jobs = useResultImportJobs();
  const q = useImportJob(jobId);
  const publish = usePublishImport();

  const onPublish = async () => {
    if (!jobId) return;
    try {
      await publish.mutateAsync(jobId);
      fb.done(t('imports.publishedDone'));
    } catch (e) {
      fb.failed(e);
    }
  };

  const job = q.data;

  return (
    <div>
      <PageHeader title={t('imports.title')} subTitle={t('imports.subTitle')} />
      <Card size="small" style={{ marginBottom: 16 }}>
        <Select<UUID>
          style={{ width: '100%', maxWidth: 480 }}
          aria-label={t('imports.job')}
          placeholder={t('imports.job')}
          allowClear
          loading={jobs.isLoading}
          value={jobId}
          onChange={(v) => onJobChange(v ?? undefined)}
          options={[...(jobs.data ?? [])]
            .sort((a, b) => (a.createdAt < b.createdAt ? 1 : -1))
            .map((j) => ({
              value: j.id,
              label: t('imports.jobLabel', { at: formatDateTime(j.createdAt), rows: j.rowCount, status: t(`status.${j.status}`, { defaultValue: j.status }) }),
            }))}
        />
      </Card>

      {!jobId ? (
        <Empty description={t('imports.enterJob')} />
      ) : q.isLoading ? (
        <Skeleton active />
      ) : q.error ? (
        <ProblemAlert error={q.error} />
      ) : job ? (
        <Card
          size="small"
          title={<AreaStatusTag status={job.status} />}
          extra={
            <PermissionGate anyOf={P.RESULT_IMPORT}>
              {job.status === 'STAGED' ? (
                <ConfirmButton type="primary" title={t('imports.confirmPublish')} loading={publish.isPending} onConfirm={onPublish}>
                  {t('imports.publish')}
                </ConfirmButton>
              ) : null}
            </PermissionGate>
          }
        >
          {publish.error ? <ProblemAlert error={publish.error} style={{ marginBottom: 12 }} /> : null}
          <DescriptionList
            style={{ marginBottom: 16 }}
            items={[
              { label: t('imports.staged'), value: job.stagedLines },
              { label: t('imports.published'), value: job.publishedLines },
            ]}
          />
          <DataTable<PublishedPeriod>
            rowKey="resultId"
            data={job.periods}
            title={() => t('imports.periods')}
            columns={[
              {
                title: t('imports.periodStart'),
                dataIndex: 'periodStart',
                render: (d: string, p: PublishedPeriod) => (
                  <Link to="/attendance/periods/$periodId" params={{ periodId: p.periodId }}>
                    {formatDate(d)}
                  </Link>
                ),
              },
              {
                title: t('field.version'),
                dataIndex: 'version',
                render: (v: number, p: PublishedPeriod) => (
                  <Link to="/attendance/attendance-results/$resultId" params={{ resultId: p.resultId }}>
                    v{v}
                  </Link>
                ),
              },
              { title: t('imports.lines'), dataIndex: 'lines' },
            ]}
          />
        </Card>
      ) : null}
    </div>
  );
}
