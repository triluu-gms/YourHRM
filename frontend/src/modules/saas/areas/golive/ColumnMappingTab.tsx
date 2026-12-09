import { useMemo, useState } from 'react';
import { Link } from '@tanstack/react-router';
import { Alert, Button, Empty, Select, Space, Tag, Typography } from 'antd';
import { SaveOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { pick, type ColumnMappingEntry, type Dashboard, type JobInfo } from './api';
import { useImportJob, useImportTypes, useMapColumns } from './queries';
import { AreaStatus } from './components';
import { GOLIVE_NS } from './i18n';

/** Core maps columns after the file check and before sign-off. */
const MAPPABLE = ['VALIDATED', 'RECONCILED'];

/**
 * US-SAAS-062: the columns of an opening-balance file that its template does not know. Each one is mapped to a
 * template field (`FIELD:<key>`, the job is validated again) or kept as a document (`DOCUMENT`); an unmapped column
 * blocks sign-off and commit. The mapping is Core's (`POST /core/imports/jobs/{id}/column-mappings`).
 */
export function ColumnMappingTab({ dashboard }: { dashboard: Dashboard }) {
  const { t } = useTranslation(GOLIVE_NS);
  const jobs = useMemo(() => {
    const out: JobInfo[] = [];
    for (const s of dashboard.steps) for (const it of s.importTypes) if (it.latestJob && it.latestJob.mode === 'OPENING_BALANCE') out.push(it.latestJob);
    return out.sort((a, b) => b.unmappedColumns - a.unmappedColumns);
  }, [dashboard]);
  const [jobId, setJobId] = useState<UUID | null>(null);
  const selected = jobId ?? jobs.find((j) => j.unmappedColumns > 0)?.jobId ?? jobs[0]?.jobId ?? null;
  if (jobs.length === 0) return <Empty description={t('columns.noJobs')} />;
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        {t('columns.hint')}
      </Typography.Paragraph>
      <Space wrap>
        <Select<UUID>
          aria-label={t('columns.job')}
          style={{ minWidth: 360 }}
          value={selected ?? undefined}
          onChange={setJobId}
          options={jobs.map((j) => ({
            value: j.jobId,
            label: `${j.importType} · ${t(`jobStatus.${j.status}`, { defaultValue: j.status })}${
              j.unmappedColumns > 0 ? ` · ${t('columns.unmappedCount', { count: j.unmappedColumns })}` : ''
            }`,
          }))}
        />
      </Space>
      {selected ? <JobColumns key={selected} planId={dashboard.plan.id} jobId={selected} locked={dashboard.plan.status === 'LOCKED'} /> : null}
    </Space>
  );
}

function JobColumns({ planId, jobId, locked }: { planId: UUID; jobId: UUID; locked: boolean }) {
  const { t, i18n } = useTranslation(GOLIVE_NS);
  const q = useImportJob(jobId);
  const types = useImportTypes();
  const map = useMapColumns(planId, jobId);
  const fb = useFeedback();
  const job = q.data;
  // the user's edits over the stored mapping; cleared after each save (the job comes back mapped)
  const [edits, setEdits] = useState<Record<number, string | null>>({});
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!job) return <DataTable data={[]} isLoading />;
  const columns = job.columnMappings ?? [];
  const targets: Record<number, string | null> = Object.fromEntries(columns.map((c) => [c.index, c.index in edits ? (edits[c.index] ?? null) : (c.target ?? null)]));
  const type = types.data?.find((x) => x.code === job.importType);
  const options = [
    { value: 'DOCUMENT', label: t('columns.document') },
    ...(type?.columns ?? []).map((c) => ({ value: `FIELD:${c.key}`, label: `${pick(i18n.language, c.headerVi, c.headerEn)} (${c.key})` })),
  ];
  const editable = !locked && MAPPABLE.includes(job.status);
  const changed = columns.some((c) => (targets[c.index] ?? null) !== (c.target ?? null));
  const save = async () => {
    try {
      await map.mutateAsync(columns.map((c) => ({ index: c.index, header: c.header, target: targets[c.index] ?? null })));
      setEdits({});
      fb.saved(t('columns.saved'));
    } catch {
      // shown above the table
    }
  };
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Space wrap>
        <AreaStatus group="jobStatus" status={job.status} />
        <Link to="/core/imports/$jobId" params={{ jobId }}>
          {t('plan.openJob')}
        </Link>
      </Space>
      {!editable && columns.length > 0 ? <Alert type="info" showIcon message={locked ? t('columns.locked') : t('columns.notMappable')} /> : null}
      {map.error ? <ProblemAlert error={map.error} /> : null}
      <DataTable<ColumnMappingEntry>
        rowKey="index"
        data={columns}
        size="small"
        locale={{ emptyText: t('columns.none') }}
        columns={[
          { title: '#', dataIndex: 'index', width: 56, render: (i: number) => i + 1 },
          { title: t('columns.header'), dataIndex: 'header', render: (h: string) => <code>{h}</code> },
          {
            title: t('columns.target'),
            key: 'target',
            render: (_: unknown, c) => (
              <Select<string>
                aria-label={t('columns.targetOf', { header: c.header })}
                style={{ minWidth: 280 }}
                allowClear
                showSearch
                optionFilterProp="label"
                placeholder={t('columns.unmapped')}
                disabled={!editable}
                value={targets[c.index] ?? undefined}
                onChange={(v) => setEdits((x) => ({ ...x, [c.index]: v ?? null }))}
                options={options}
              />
            ),
          },
          {
            title: t('field.status'),
            key: 'state',
            render: (_: unknown, c) =>
              c.target ? (
                <Space size={4} direction="vertical">
                  <Tag color="green">{t('columns.mapped')}</Tag>
                  {c.mappedAt ? <Typography.Text type="secondary" style={{ fontSize: 12 }}>{formatDateTime(c.mappedAt)}</Typography.Text> : null}
                </Space>
              ) : (
                <Tag color="red">{t('columns.unmapped')}</Tag>
              ),
          },
        ]}
      />
      {columns.length > 0 ? (
        <PermissionGate anyOf={P.GOLIVE_UPDATE}>
          <Button type="primary" icon={<SaveOutlined />} disabled={!editable || !changed} loading={map.isPending} onClick={() => void save()}>
            {t('columns.save')}
          </Button>
        </PermissionGate>
      ) : null}
    </Space>
  );
}
