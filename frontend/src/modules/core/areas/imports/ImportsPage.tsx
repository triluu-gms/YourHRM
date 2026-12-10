import { useState } from 'react';
import { Alert, Button, Select, Space, Tabs } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { Link, useNavigate } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { DataTable, PageHeader } from '@/shared/components';
import { PermissionGate } from '@/shared/auth';
import { formatDateTime } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { useLegalEntities } from '../employer/queries';
import { legalEntityLabel } from '../employer/widgets';
import { IMPORTS_NS } from './i18n';
import { ALL_STATUSES, typeName, type ImportJob, type JobStatus } from './api';
import { useImportJobs, useImportTypes } from './queries';
import { JobProgress, JobStatusTag } from './components';
import { UploadDrawer } from './UploadDrawer';
import { TemplatesTab } from './TemplatesTab';

/**
 * `/core/imports`: the jobs the caller may see, newest first, and the template catalogue to download the Excel
 * template of every import type (US-CORE-110..117).
 */
export function ImportsPage({ initialType, initialTab = 'jobs' }: { initialType?: string; initialTab?: 'jobs' | 'templates' }) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const navigate = useNavigate();
  const [importType, setImportType] = useState<string | undefined>(initialType);
  const [status, setStatus] = useState<JobStatus | undefined>();
  const [tab, setTab] = useState<string>(initialTab);
  const [uploading, setUploading] = useState(false);
  const [uploadType, setUploadType] = useState<string | undefined>();
  const types = useImportTypes();
  const jobs = useImportJobs({ importType, status });
  const entities = useLegalEntities();

  const entityName = (id?: string | null) => {
    if (!id) return '—';
    const le = entities.data?.find((x) => x.id === id);
    return le ? legalEntityLabel(le) : id;
  };

  return (
    <>
      <PageHeader
        title={t('page.title')}
        subTitle={t('page.subtitle')}
        extra={
          <PermissionGate anyOf={P.IMPORT_RUN}>
            <Button
              type="primary"
              icon={<UploadOutlined />}
              disabled={!types.data?.length}
              onClick={() => {
                setUploadType(importType);
                setUploading(true);
              }}
            >
              {t('page.upload')}
            </Button>
          </PermissionGate>
        }
      />

      {types.data && types.data.length === 0 ? <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('page.noTypes')} /> : null}

      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          {
            key: 'jobs',
            label: t('page.tabJobs'),
            children: (
              <>
            <Space wrap style={{ marginBottom: 16 }}>
              <Select
                allowClear
                showSearch
                optionFilterProp="label"
                aria-label={t('page.filterType')}
                placeholder={t('page.filterType')}
                style={{ width: 280 }}
                value={importType}
                onChange={setImportType}
                options={(types.data ?? []).map((x) => ({ value: x.code, label: typeName(types.data, x.code, i18n.language) }))}
              />
              <Select
                allowClear
                aria-label={t('page.filterStatus')}
                placeholder={t('page.filterStatus')}
                style={{ width: 200 }}
                value={status}
                onChange={setStatus}
                options={ALL_STATUSES.map((s) => ({ value: s, label: t(`status.${s}`) }))}
              />
            </Space>

            <DataTable<ImportJob>
              data={jobs.data}
              isLoading={jobs.isLoading}
              error={jobs.error}
              locale={{ emptyText: t('page.empty') }}
              columns={[
                {
                  title: t('col.createdAt'),
                  dataIndex: 'createdAt',
                  render: (v: string, j) => (
                    <Link to="/core/imports/$jobId" params={{ jobId: j.id }}>
                      {formatDateTime(v)}
                    </Link>
                  ),
                },
                { title: t('col.type'), dataIndex: 'importType', render: (c: string) => typeName(types.data, c, i18n.language) },
                { title: t('col.mode'), dataIndex: 'mode', render: (m: string) => t(`mode.${m}`) },
                { title: t('col.legalEntity'), dataIndex: 'legalEntityId', render: (id: string | null) => entityName(id) },
                { title: t('col.status'), dataIndex: 'status', render: (s: JobStatus) => <JobStatusTag status={s} /> },
                { title: t('col.rows'), dataIndex: 'rowCount', align: 'right' },
                { title: t('col.errors'), dataIndex: 'errorCount', align: 'right' },
                { title: t('col.warnings'), dataIndex: 'warningCount', align: 'right' },
                { title: t('col.progress'), key: 'progress', render: (_, j) => <JobProgress job={j} /> },
              ]}
            />
              </>
            ),
          },
          {
            key: 'templates',
            label: t('page.tabTemplates'),
            children: (
              <TemplatesTab
                onUpload={(code) => {
                  setUploadType(code);
                  setUploading(true);
                }}
              />
            ),
          },
        ]}
      />

      <UploadDrawer
        open={uploading}
        initialType={uploadType}
        onClose={() => setUploading(false)}
        onUploaded={(job) => void navigate({ to: '/core/imports/$jobId', params: { jobId: job.id } })}
      />
    </>
  );
}
