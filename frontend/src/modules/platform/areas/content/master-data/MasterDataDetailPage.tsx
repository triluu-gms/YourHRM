import { useState, type ReactNode } from 'react';
import { Alert, Button, Card, Input, Modal, Space, Statistic, Tabs, Tag, Tooltip, Typography, Upload } from 'antd';
import { UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { ConfirmButton, DataTable, DescriptionList, PageHeader, ProblemAlert, StatusTag, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { PlatformRoles as R } from '../../../menu';
import { RoleGate, useOperator } from '../shared/operator';
import { useStatusLabels } from '../shared/labels';
import { CONTENT_NS } from '../i18n';
import type { DatasetDiff, ReleaseIssue, ReleaseView } from './api';
import {
  useApproveRelease,
  useDiff,
  usePublishRelease,
  useRelease,
  useSendBackRelease,
  useSubmitRelease,
  useUploadRelease,
  useValidation,
  useWithdrawRelease,
} from './queries';
import { ReleaseDrawer } from './MasterDataPage';

/** Dataset codes of `itemCounts` (`MasterDataReleaseTarget.Release.counts`) and the content list each one counts. */
const DATASETS: [string, keyof NonNullable<ReleaseView['content']>][] = [
  ['COUNTRY', 'countries'],
  ['ADMIN_UNIT', 'adminUnits'],
  ['ADMIN_UNIT_MAPPING', 'adminUnitMappings'],
  ['BANK', 'banks'],
  ['BANK_BRANCH', 'bankBranches'],
];

/** One release: datasets, validation, diff against Core's store, four-eyes review and publication. */
export function MasterDataDetailPage({ releaseId }: { releaseId: UUID }) {
  const { t, i18n } = useTranslation(CONTENT_NS);
  const en = i18n.language.startsWith('en');
  const labels = useStatusLabels();
  const q = useRelease(releaseId);
  const r = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!r) return <Card loading />;
  const counts = r.itemCounts ?? {};
  return (
    <div>
      <PageHeader
        title={r.releaseNo ? `#${r.releaseNo} · ${r.title}` : r.title}
        breadcrumb={[{ label: t('md.title'), to: '/platform/master-data' }, { label: r.title }]}
        extra={<ReleaseActions release={r} />}
      >
        <StatusTag status={r.status} labels={labels} />
      </PageHeader>
      {r.lastError ? (
        <Alert type="error" showIcon style={{ marginBottom: 16 }} message={t('md.lastError', { at: r.lastAttemptAt ? formatDateTime(r.lastAttemptAt) : '' })} description={r.lastError} />
      ) : null}
      {r.reviewNote ? <Alert type={r.status === 'DRAFT' ? 'warning' : 'info'} showIcon style={{ marginBottom: 16 }} message={t('md.reviewNote')} description={r.reviewNote} /> : null}
      <DescriptionList
        style={{ marginBottom: 16 }}
        items={[
          { label: t('md.effectiveDate'), value: formatDate(r.effectiveDate) },
          { label: t('md.author'), value: r.createdByName },
          { label: t('md.submittedAt'), value: r.submittedAt ? formatDateTime(r.submittedAt) : null },
          { label: t('md.reviewedAt'), value: r.reviewedAt ? formatDateTime(r.reviewedAt) : null },
          { label: t('legal.publishedAt'), value: r.publishedAt ? formatDateTime(r.publishedAt) : null },
          { label: t('md.notice'), value: en ? r.noticeEn : r.noticeVi, span: 3 },
        ]}
      />
      <Space wrap size="large" style={{ marginBottom: 16 }}>
        {DATASETS.map(([code, list]) => (
          <Statistic key={code} title={t(`md.datasetCode.${code}`)} value={counts[code] ?? r.content?.[list]?.length ?? 0} />
        ))}
      </Space>
      <Tabs
        items={[
          { key: 'validation', label: t('md.tabValidation'), children: <ValidationTab releaseId={r.id} /> },
          { key: 'diff', label: t('md.tabDiff'), children: <DiffTab releaseId={r.id} /> },
        ]}
      />
    </div>
  );
}

function ValidationTab({ releaseId }: { releaseId: UUID }) {
  const { t } = useTranslation(CONTENT_NS);
  const q = useValidation(releaseId);
  if (q.data && q.data.length === 0) return <Alert type="success" showIcon message={t('md.valid')} />;
  return (
    <>
      {q.data ? <Alert type="error" showIcon style={{ marginBottom: 12 }} message={t('md.issues', { count: q.data.length })} /> : null}
      <DataTable<ReleaseIssue>
        rowKey={(i) => `${i.dataset}-${i.key}-${i.code}-${i.message}`}
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('md.datasetCol'), dataIndex: 'dataset', render: (d: string) => t(`md.datasetCode.${d}`, { defaultValue: d }) },
          { title: t('md.rowKey'), dataIndex: 'key', render: (k?: string | null) => k ?? '—' },
          { title: t('md.issueCode'), dataIndex: 'code', render: (c: string) => <Tag>{c}</Tag> },
          { title: t('md.message'), dataIndex: 'message' },
        ]}
      />
    </>
  );
}

function DiffTab({ releaseId }: { releaseId: UUID }) {
  const { t } = useTranslation(CONTENT_NS);
  const q = useDiff(releaseId, true);
  return (
    <DataTable<DatasetDiff>
      rowKey="dataset"
      data={q.data}
      isLoading={q.isLoading}
      error={q.error}
      expandable={{
        rowExpandable: (d) => d.added.length > 0 || Object.keys(d.changed).length > 0,
        expandedRowRender: (d) => (
          <div>
            {d.added.length ? (
              <Typography.Paragraph>
                <strong>{t('md.added')}:</strong> {d.added.join(', ')}
              </Typography.Paragraph>
            ) : null}
            {Object.entries(d.changed).map(([key, fields]) => (
              <div key={key}>
                <Typography.Text code>{key}</Typography.Text> {fields.join(', ')}
              </div>
            ))}
          </div>
        ),
      }}
      columns={[
        { title: t('md.datasetCol'), dataIndex: 'dataset', render: (d: string) => t(`md.datasetCode.${d}`, { defaultValue: d }) },
        { title: t('md.added'), key: 'added', render: (_: unknown, d) => d.added.length },
        { title: t('md.changed'), key: 'changed', render: (_: unknown, d) => Object.keys(d.changed).length },
        { title: t('md.unchanged'), dataIndex: 'unchanged' },
      ]}
    />
  );
}

function ReleaseActions({ release: r }: { release: ReleaseView }) {
  const { t } = useTranslation(CONTENT_NS);
  const feedback = useFeedback();
  const operator = useOperator().data;
  const isAuthor = operator?.operatorId === r.createdBy;
  const upload = useUploadRelease(r.id);
  const submit = useSubmitRelease(r.id);
  const approve = useApproveRelease(r.id);
  const sendBack = useSendBackRelease(r.id);
  const publish = usePublishRelease(r.id);
  const withdraw = useWithdrawRelease(r.id);
  const [editing, setEditing] = useState(false);
  const [review, setReview] = useState<'approve' | 'return' | null>(null);
  const [note, setNote] = useState('');
  const run = async (fn: () => Promise<unknown>) => {
    try {
      await fn();
      feedback.done();
    } catch (e) {
      feedback.failed(e);
    }
  };
  const fourEyes = (node: ReactNode) => (
    <Tooltip title={isAuthor ? t('md.fourEyes') : undefined}>
      <span>{node}</span>
    </Tooltip>
  );
  const reviewMutation = review === 'approve' ? approve : sendBack;
  return (
    <>
      {r.status === 'DRAFT' ? (
        <RoleGate anyOf={R.MASTER_DATA_AUTHOR}>
          <Button onClick={() => setEditing(true)}>{t('common.edit')}</Button>
          <Upload
            accept=".xlsx"
            showUploadList={false}
            beforeUpload={(file) => {
              void run(() => upload.mutateAsync(file));
              return false;
            }}
          >
            <Button icon={<UploadOutlined />} loading={upload.isPending}>
              {t('md.upload')}
            </Button>
          </Upload>
          <ConfirmButton type="primary" title={t('md.submitConfirm')} loading={submit.isPending} onConfirm={() => run(() => submit.mutateAsync(undefined))}>
            {t('md.submit')}
          </ConfirmButton>
        </RoleGate>
      ) : null}
      {r.status === 'IN_REVIEW' ? (
        <RoleGate anyOf={R.MASTER_DATA_APPROVER}>
          {fourEyes(
            <Button disabled={isAuthor} onClick={() => setReview('return')}>
              {t('md.sendBack')}
            </Button>,
          )}
          {fourEyes(
            <Button type="primary" disabled={isAuthor} onClick={() => setReview('approve')}>
              {t('legal.approve')}
            </Button>,
          )}
        </RoleGate>
      ) : null}
      {r.status === 'APPROVED' ? (
        <RoleGate anyOf={R.MASTER_DATA_APPROVER}>
          {fourEyes(
            <ConfirmButton type="primary" disabled={isAuthor} title={t('md.publishConfirm')} loading={publish.isPending} onConfirm={() => run(() => publish.mutateAsync(undefined))}>
              {r.lastError ? t('md.retryPublish') : t('legal.publish')}
            </ConfirmButton>,
          )}
        </RoleGate>
      ) : null}
      {r.status !== 'PUBLISHED' && r.status !== 'WITHDRAWN' ? (
        <RoleGate anyOf={[R.MASTER_DATA_AUTHOR, R.MASTER_DATA_APPROVER]}>
          <ConfirmButton danger title={t('md.withdrawConfirm')} loading={withdraw.isPending} onConfirm={() => run(() => withdraw.mutateAsync(undefined))}>
            {t('tpl.withdraw')}
          </ConfirmButton>
        </RoleGate>
      ) : null}
      {editing ? <ReleaseDrawer release={r} onClose={() => setEditing(false)} /> : null}
      <Modal
        open={review !== null}
        title={review === 'approve' ? t('legal.approve') : t('md.sendBack')}
        okText={review === 'approve' ? t('legal.approve') : t('md.sendBack')}
        okButtonProps={{ disabled: review === 'return' && !note.trim(), loading: reviewMutation.isPending }}
        onCancel={() => setReview(null)}
        destroyOnHidden
        onOk={async () => {
          try {
            if (review === 'approve') await approve.mutateAsync(note.trim() || undefined);
            else await sendBack.mutateAsync(note.trim());
            feedback.done();
            setReview(null);
            setNote('');
          } catch {
            // shown in the modal
          }
        }}
      >
        {reviewMutation.error ? <ProblemAlert error={reviewMutation.error} style={{ marginBottom: 12 }} /> : null}
        <Input.TextArea
          rows={3}
          aria-label={t('md.reviewNote')}
          placeholder={review === 'return' ? t('md.sendBackHint') : t('md.approveNoteHint')}
          value={note}
          onChange={(e) => setNote(e.target.value)}
        />
      </Modal>
    </>
  );
}
