import { useMemo } from 'react';
import { Progress, Table, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { IMPORTS_NS } from './i18n';
import {
  RUNNING_STATUSES,
  type ImportColumn,
  type ImportJob,
  type JobStatus,
  type ReconciliationStatus,
  type RowStatus,
} from './api';

const JOB_COLOURS: Record<JobStatus, string> = {
  UPLOADED: 'processing',
  PARSING: 'processing',
  PARSED: 'processing',
  VALIDATING: 'processing',
  VALIDATED: 'blue',
  RECONCILED: 'gold',
  SIGNED_OFF: 'cyan',
  COMMITTING: 'processing',
  COMMITTED: 'green',
  FAILED: 'red',
  ROLLED_BACK: 'orange',
  CANCELLED: 'default',
  PURGED: 'default',
};

const ROW_COLOURS: Record<RowStatus, string> = {
  PARSED: 'default',
  VALID: 'green',
  WARNING: 'gold',
  ERROR: 'red',
  COMMITTED: 'blue',
  SKIPPED: 'default',
};

const RECON_COLOURS: Record<ReconciliationStatus, string> = { MATCHED: 'green', MISMATCH: 'red', WAIVED: 'gold' };

export function JobStatusTag({ status }: { status: JobStatus }) {
  const { t } = useTranslation(IMPORTS_NS);
  return <Tag color={JOB_COLOURS[status] ?? 'default'}>{t(`status.${status}`, { defaultValue: status })}</Tag>;
}

export function RowStatusTag({ status }: { status: RowStatus }) {
  const { t } = useTranslation(IMPORTS_NS);
  return <Tag color={ROW_COLOURS[status] ?? 'default'}>{t(`rowStatus.${status}`, { defaultValue: status })}</Tag>;
}

export function ReconStatusTag({ status }: { status: ReconciliationStatus }) {
  const { t } = useTranslation(IMPORTS_NS);
  return <Tag color={RECON_COLOURS[status] ?? 'default'}>{t(`reconStatus.${status}`, { defaultValue: status })}</Tag>;
}

/** Processed / total rows of a job; animated while a worker is busy. */
export function JobProgress({ job, size = 'small' }: { job: ImportJob; size?: 'small' | 'default' }) {
  const percent = job.rowCount > 0 ? Math.min(100, Math.round((job.processedCount * 100) / job.rowCount)) : 0;
  const running = RUNNING_STATUSES.includes(job.status);
  const status = job.status === 'FAILED' ? 'exception' : running ? 'active' : percent === 100 ? 'success' : 'normal';
  return (
    <Progress
      size={size}
      percent={running && job.rowCount === 0 ? 0 : percent}
      status={status}
      style={{ minWidth: 120, marginBottom: 0 }}
    />
  );
}

/** The columns of an import type's template: header in the UI language, key, required flag and hint. */
export function TemplateColumnsTable({ columns, title }: { columns: ImportColumn[]; title?: string }) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const en = i18n.language.startsWith('en');
  const tableColumns = useMemo(
    () => [
      {
        title: t('upload.column'),
        key: 'header',
        render: (_: unknown, c: ImportColumn) => (
          <span>
            {en ? c.headerEn : c.headerVi} <Typography.Text type="secondary" style={{ fontSize: 12 }}>({c.key})</Typography.Text>
          </span>
        ),
      },
      {
        title: t('upload.required'),
        dataIndex: 'required',
        width: 90,
        render: (r: boolean) => (r ? <Tag color="red">{t('upload.required')}</Tag> : null),
      },
      { title: t('upload.hint'), key: 'hint', render: (_: unknown, c: ImportColumn) => (en ? c.hintEn : c.hintVi) ?? '' },
    ],
    [t, en],
  );
  return (
    <Table<ImportColumn>
      size="small"
      rowKey="key"
      title={title ? () => title : undefined}
      pagination={false}
      dataSource={columns}
      columns={tableColumns}
    />
  );
}
