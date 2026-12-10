import { useMemo, useState } from 'react';
import { Alert, Button, Card, Form, Input, Modal, Segmented, Space, Spin, Tabs, Typography } from 'antd';
import { DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { Link } from '@tanstack/react-router';
import { ApiProblem, type UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, usePaging, useFeedback } from '@/shared/components';
import { PermissionGate } from '@/shared/auth';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { CorePermissions as P } from '../../permissions';
import { useLegalEntities } from '../employer/queries';
import { legalEntityLabel } from '../employer/widgets';
import { IMPORTS_NS } from './i18n';
import {
  CANCELLABLE_STATUSES,
  RECONCILED_STATUSES,
  RUNNING_STATUSES,
  canCommit,
  canRollback,
  fileLanguage,
  importsApi,
  typeName,
  type ImportJob,
  type ImportRow,
  type ImportTypeView,
  type ReconciliationLine,
  type RowStatus,
} from './api';
import {
  useCancelImport,
  useCommitImport,
  useImportJob,
  useImportRows,
  useImportTypes,
  useRollbackImport,
  useSignOffImport,
  useWaiveDifference,
} from './queries';
import { JobProgress, JobStatusTag, ReconStatusTag, RowStatusTag } from './components';

const ROW_FILTERS: readonly RowStatus[] = ['ERROR', 'WARNING', 'VALID', 'COMMITTED', 'SKIPPED'];

/** `/core/imports/$jobId`: progress, dry-run result, error file, reconciliation and sign-off, commit and rollback. */
export function ImportJobPage({ jobId }: { jobId: UUID }) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const fb = useFeedback();
  const query = useImportJob(jobId);
  const types = useImportTypes();
  const entities = useLegalEntities();
  const commit = useCommitImport();
  const cancel = useCancelImport();
  const rollback = useRollbackImport();
  const signOff = useSignOffImport();
  const [actionError, setActionError] = useState<unknown>();
  const lang = fileLanguage(i18n.language);

  const job = query.data;
  if (query.isLoading) return <Spin />;
  if (!job) return <ProblemAlert error={query.error} />;

  const type = types.data?.find((x) => x.code === job.importType);
  const running = RUNNING_STATUSES.includes(job.status);
  const opening = job.mode === 'OPENING_BALANCE';
  const openDifferences = job.reconciliation.filter((r) => r.status === 'MISMATCH').length;
  // rows in error block the sign-off of an all-or-nothing type (the backend refuses it with job-has-errors)
  const errorsBlock = job.errorCount > 0 && !type?.partialCommit;
  // the report (with its sign-off block) exists from the reconciliation on, also when no control total was given
  const reconciled = RECONCILED_STATUSES.includes(job.status);
  const entity = entities.data?.find((x) => x.id === job.legalEntityId);

  const act = async (run: () => Promise<unknown>, done: string) => {
    setActionError(undefined);
    try {
      await run();
      fb.done(done);
    } catch (e) {
      setActionError(e);
    }
  };

  const download = async (run: () => Promise<void>) => {
    try {
      await run();
    } catch (e) {
      fb.failed(e);
    }
  };

  const blockers =
    actionError instanceof ApiProblem && actionError.code === 'rollback-blocked' && Array.isArray(actionError.problem.blockers)
      ? (actionError.problem.blockers as string[])
      : [];

  return (
    <>
      <PageHeader
        title={t('job.title', { type: typeName(types.data, job.importType, i18n.language) })}
        subTitle={<JobStatusTag status={job.status} />}
        breadcrumb={[{ label: t('job.back'), to: '/core/imports' }, { label: formatDateTime(job.createdAt) }]}
        extra={
          <>
            {job.errorCount > 0 || job.warningCount > 0 ? (
              <Button icon={<DownloadOutlined />} onClick={() => void download(() => importsApi.downloadErrorFile(job.id, lang))}>
                {t('job.errorFile')}
              </Button>
            ) : null}
            {opening && reconciled ? (
              <Button icon={<DownloadOutlined />} onClick={() => void download(() => importsApi.downloadReconciliation(job.id, lang))}>
                {t('job.reconciliationReport')}
              </Button>
            ) : null}
            {job.status === 'COMMITTED' && job.importType.startsWith('ATT_PUNCH_') ? (
              // T&A owns the batch (void, US-ATT-020); linked by URL only (module boundary), permission code of att.
              <PermissionGate anyOf="att.punch.view">
                <Link to="/attendance/punch-imports" search={{ importJobId: job.id }}>
                  <Button>{t('job.punchBatch')}</Button>
                </Link>
              </PermissionGate>
            ) : null}
            <PermissionGate anyOf={P.IMPORT_RUN}>
              {job.status === 'RECONCILED' ? (
                <ConfirmButton
                  type="primary"
                  disabled={openDifferences > 0 || errorsBlock}
                  loading={signOff.isPending}
                  title={t('job.signOffConfirm')}
                  onConfirm={() => act(() => signOff.mutateAsync(job.id), t('job.signedOff'))}
                >
                  {t('job.signOff')}
                </ConfirmButton>
              ) : null}
              {canCommit(job, type) ? (
                <ConfirmButton
                  type="primary"
                  loading={commit.isPending}
                  title={t('job.commitConfirm', { rows: job.rowCount - job.errorCount })}
                  onConfirm={() => act(() => commit.mutateAsync(job.id), t('job.commitStarted'))}
                >
                  {t('job.commit')}
                </ConfirmButton>
              ) : null}
              {canRollback(job) ? (
                <ConfirmButton
                  danger
                  loading={rollback.isPending}
                  title={t('job.rollbackConfirm')}
                  onConfirm={() => act(() => rollback.mutateAsync(job.id), t('job.rolledBack'))}
                >
                  {t('job.rollback')}
                </ConfirmButton>
              ) : null}
              {CANCELLABLE_STATUSES.includes(job.status) ? (
                <ConfirmButton
                  loading={cancel.isPending}
                  title={t('job.cancelConfirm')}
                  onConfirm={() => act(() => cancel.mutateAsync(job.id), t('job.cancelled'))}
                >
                  {t('job.cancel')}
                </ConfirmButton>
              ) : null}
            </PermissionGate>
          </>
        }
      />

      {blockers.length ? (
        <Alert
          type="error"
          showIcon
          closable
          onClose={() => setActionError(undefined)}
          style={{ marginBottom: 16 }}
          message={t('job.blockers')}
          description={
            <ul style={{ margin: 0, paddingLeft: 20 }}>
              {blockers.map((b) => (
                <li key={b}>{b}</li>
              ))}
            </ul>
          }
        />
      ) : actionError ? (
        <ProblemAlert error={actionError} style={{ marginBottom: 16 }} />
      ) : null}

      <StatusHint job={job} type={type} running={running} openDifferences={openDifferences} />

      <Card size="small" style={{ marginBottom: 16 }}>
        <Space direction="vertical" style={{ width: '100%' }}>
          <Typography.Text>{t('job.progress', { done: job.processedCount, total: job.rowCount })}</Typography.Text>
          <JobProgress job={job} size="default" />
        </Space>
      </Card>

      <DescriptionList
        style={{ marginBottom: 16 }}
        title={t('job.summary')}
        items={[
          { label: t('col.mode'), value: t(`mode.${job.mode}`) },
          { label: t('col.legalEntity'), value: entity ? legalEntityLabel(entity) : job.legalEntityId },
          { label: t('job.asOfDate'), value: job.asOfDate ? formatDate(job.asOfDate) : null, hideEmpty: true },
          { label: t('col.rows'), value: formatNumber(job.rowCount) },
          { label: t('col.errors'), value: formatNumber(job.errorCount) },
          { label: t('col.warnings'), value: formatNumber(job.warningCount) },
          { label: t('job.createdAt'), value: formatDateTime(job.createdAt) },
          { label: t('job.signedOffAt'), value: job.signedOffAt ? formatDateTime(job.signedOffAt) : null, hideEmpty: true },
          { label: t('job.committedAt'), value: job.committedAt ? formatDateTime(job.committedAt) : null, hideEmpty: true },
          {
            label: t('job.rollbackUntil'),
            value: job.status === 'COMMITTED' && job.rollbackUntil ? formatDateTime(job.rollbackUntil) : null,
            hideEmpty: true,
          },
          { label: t('job.rolledBackAt'), value: job.rolledBackAt ? formatDateTime(job.rolledBackAt) : null, hideEmpty: true },
          { label: t('job.failureReason'), value: job.failureReason, hideEmpty: true, span: 3 },
          {
            label: t('job.file'),
            value: job.fileSha256 ? <Typography.Text code copyable>{job.fileSha256}</Typography.Text> : null,
            hideEmpty: true,
            span: 3,
          },
        ]}
      />

      <Tabs
        defaultActiveKey={opening ? 'reconciliation' : 'rows'}
        items={[
          { key: 'rows', label: t('job.tabRows'), children: <RowsTab job={job} type={type} /> },
          ...(opening
            ? [{ key: 'reconciliation', label: t('job.tabReconciliation'), children: <ReconciliationTab job={job} type={type} /> }]
            : []),
        ]}
      />
    </>
  );
}

function StatusHint({
  job,
  type,
  running,
  openDifferences,
}: {
  job: ImportJob;
  type?: ImportTypeView;
  running: boolean;
  openDifferences: number;
}) {
  const { t } = useTranslation(IMPORTS_NS);
  let hint: { kind: 'info' | 'warning'; text: string } | null = null;
  if (running) hint = { kind: 'info', text: t('job.running') };
  else if (job.status === 'RECONCILED' && job.errorCount > 0 && !type?.partialCommit)
    hint = { kind: 'warning', text: t('job.errorsBlock', { count: job.errorCount }) };
  else if (job.status === 'RECONCILED')
    hint = {
      kind: openDifferences ? 'warning' : 'info',
      text: openDifferences ? `${t('job.openDifferences', { count: openDifferences })}. ${t('job.reconcileHint')}` : t('job.reconcileHint'),
    };
  else if ((job.status === 'VALIDATED' || job.status === 'SIGNED_OFF') && job.errorCount > 0 && !type?.partialCommit)
    hint = { kind: 'warning', text: t('job.errorsBlock', { count: job.errorCount }) };
  else if (job.status === 'VALIDATED') hint = { kind: 'info', text: t('job.validatedHint') };
  return hint ? <Alert type={hint.kind} showIcon style={{ marginBottom: 16 }} message={hint.text} /> : null;
}

function RowsTab({ job, type }: { job: ImportJob; type?: ImportTypeView }) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const en = i18n.language.startsWith('en');
  const [status, setStatus] = useState<RowStatus | undefined>(job.errorCount > 0 ? 'ERROR' : undefined);
  const paging = usePaging(50);
  const rows = useImportRows(job.id, status, paging.page, paging.size, job);

  const header = useMemo(() => {
    const map = new Map((type?.columns ?? []).map((c) => [c.key, en ? c.headerEn : c.headerVi]));
    return (key: string) => map.get(key) ?? key;
  }, [type, en]);

  return (
    <>
      <Segmented<string>
        style={{ marginBottom: 12 }}
        value={status ?? 'ALL'}
        onChange={(v) => {
          setStatus(v === 'ALL' ? undefined : (v as RowStatus));
          paging.reset();
        }}
        options={[{ value: 'ALL', label: t('job.allRows') }, ...ROW_FILTERS.map((s) => ({ value: s, label: t(`rowStatus.${s}`) }))]}
      />
      <DataTable<ImportRow>
        rowKey="rowNo"
        size="small"
        data={rows.data}
        isLoading={rows.isLoading}
        error={rows.error}
        locale={{ emptyText: t('job.noRows') }}
        paging={{ ...paging, hasMore: (rows.data?.length ?? 0) === paging.size }}
        columns={[
          { title: t('job.rowNo'), dataIndex: 'rowNo', width: 70 },
          { title: t('job.rowStatus'), dataIndex: 'status', width: 110, render: (s: RowStatus) => <RowStatusTag status={s} /> },
          { title: t('job.businessKey'), dataIndex: 'businessKey', render: (k?: string | null) => k ?? '—' },
          {
            title: t('job.messages'),
            key: 'messages',
            render: (_, r) =>
              r.messages?.length ? (
                <ul style={{ margin: 0, paddingLeft: 16 }}>
                  {r.messages.map((m, i) => (
                    <li key={i}>
                      <Typography.Text type={m.severity === 'ERROR' ? 'danger' : 'warning'}>
                        {m.field ? `${header(m.field)}: ` : ''}
                        {en ? m.messageEn : m.messageVi}
                      </Typography.Text>
                    </li>
                  ))}
                </ul>
              ) : null,
          },
          {
            title: t('job.values'),
            key: 'preview',
            render: (_, r) =>
              r.preview ? (
                <Typography.Text type="secondary" style={{ fontSize: 12 }}>
                  {Object.entries(r.preview)
                    .filter(([, v]) => v !== null && v !== undefined && v !== '')
                    .map(([k, v]) => `${header(k)}: ${String(v)}`)
                    .join(' · ')}
                </Typography.Text>
              ) : null,
          },
          {
            title: t('job.result'),
            dataIndex: 'commitAction',
            render: (a?: string | null) => (a ? t(`commitAction.${a}`) : null),
          },
        ]}
      />
    </>
  );
}

function ReconciliationTab({ job, type }: { job: ImportJob; type?: ImportTypeView }) {
  const { t, i18n } = useTranslation(IMPORTS_NS);
  const en = i18n.language.startsWith('en');
  const waive = useWaiveDifference();
  const fb = useFeedback();
  const [form] = Form.useForm<{ reason: string }>();
  const [target, setTarget] = useState<ReconciliationLine | undefined>();

  const checkLabel = (code: string) => {
    const c = type?.controlChecks.find((x) => x.code === code);
    return c ? (en ? c.labelEn : c.labelVi) : code;
  };
  const num = (v?: number | null) => (v === null || v === undefined ? '—' : formatNumber(v));

  const close = () => {
    setTarget(undefined);
    form.resetFields();
    waive.reset();
  };

  const submit = async () => {
    if (!target) return;
    let reason: string;
    try {
      ({ reason } = await form.validateFields());
    } catch {
      return; // shown on the field
    }
    try {
      await waive.mutateAsync({ id: job.id, reconciliationId: target.id, reason: reason.trim() });
      fb.done(t('job.waived'));
      close();
    } catch {
      // shown in the modal
    }
  };

  return (
    <>
      <DataTable<ReconciliationLine>
        size="small"
        data={job.reconciliation}
        locale={{ emptyText: t('job.noReconciliation') }}
        columns={[
          { title: t('job.check'), dataIndex: 'checkCode', render: (c: string) => checkLabel(c) },
          { title: t('job.grain'), dataIndex: 'grainKey' },
          { title: t('job.control'), dataIndex: 'controlValue', align: 'right', render: num },
          { title: t('job.staged'), dataIndex: 'stagedValue', align: 'right', render: num },
          { title: t('job.committed'), dataIndex: 'committedValue', align: 'right', render: num },
          { title: t('job.tolerance'), dataIndex: 'tolerance', align: 'right', render: num },
          { title: t('col.status'), dataIndex: 'status', render: (s: ReconciliationLine['status']) => <ReconStatusTag status={s} /> },
          { title: t('job.waiverReason'), dataIndex: 'waiverReason', render: (r?: string | null) => r ?? '' },
          {
            key: 'actions',
            render: (_, r) =>
              r.status === 'MISMATCH' && job.status === 'RECONCILED' ? (
                <PermissionGate anyOf={P.IMPORT_RUN}>
                  <Button size="small" onClick={() => setTarget(r)}>
                    {t('job.waive')}
                  </Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <Modal
        open={!!target}
        title={target ? t('job.waiveTitle', { check: checkLabel(target.checkCode) }) : ''}
        okText={t('job.waive')}
        confirmLoading={waive.isPending}
        onOk={() => void submit()}
        onCancel={close}
        destroyOnHidden
      >
        {waive.error ? <ProblemAlert error={waive.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={form} layout="vertical">
          <Form.Item
            name="reason"
            label={t('job.waiveReason')}
            rules={[{ required: true, whitespace: true, message: t('job.waiveReasonRequired') }]}
          >
            <Input.TextArea rows={3} maxLength={1000} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
