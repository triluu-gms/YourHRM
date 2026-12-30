import { useState } from 'react';
import { Alert, Button, Card, Empty, Form, Select, Skeleton, Space, Tabs, Tag, Timeline, Typography, Upload } from 'antd';
import { MailOutlined, UploadOutlined } from '@ant-design/icons';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import {
  ConfirmButton,
  DataTable,
  DescriptionList,
  FormDrawer,
  MaskedField,
  PageHeader,
  ProblemAlert,
  StatusTag,
  useFeedback,
} from '@/shared/components';
import { formatDate, formatDateTime, formatMoney } from '@/shared/format';
import { RecruitmentPermissions as P } from '../../permissions';
import { candidatesApi, FILE_TYPES, SENSITIVE_FILE_TYPES, type CandidateView, type ApplicationView, type DuplicateView, type FileView, type TimelineEntry } from './api';
import {
  useApplications,
  useCandidate,
  useCandidateDuplicates,
  useCandidateFiles,
  useCandidateTimeline,
  useRecMutation,
} from './queries';
import { ParseReviewDrawer } from './ParseReviewDrawer';
import { ApplicationLinks, MessageTemplateSelect, NS, StageTag, useCodeLabel } from './components';

/** Tag colour of a Core antivirus scan status (D-rec-r2-dev4-06). */
const SCAN_COLOUR: Record<string, string> = {
  PENDING: 'processing',
  CLEAN: 'success',
  SKIPPED: 'default',
  INFECTED: 'error',
  ERROR: 'warning',
  UNKNOWN: 'default',
};

/** Core hands out a file only once its scan is CLEAN (or SKIPPED); no status = an older server, let it decide. */
const fileOpenable = (f: FileView) => !f.scanStatus || f.scanStatus === 'CLEAN' || f.scanStatus === 'SKIPPED';

/** Send one templated message (BR-REC-030); the body is rendered and delivered by the server, only the log is kept. */
export function SendMessageDrawer({
  candidateId,
  applications,
  open,
  onClose,
}: {
  candidateId: UUID;
  applications: ApplicationView[];
  open: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const [form] = Form.useForm();
  const send = useRecMutation((v: { templateCode: string; applicationId?: UUID; locale?: string }) =>
    candidatesApi.send(candidateId, v),
  );
  const submit = async () => {
    const v = await form.validateFields();
    const m = await send.mutateAsync(v);
    feedback.done(t(`messageStatus.${m.status}`, { defaultValue: m.status }));
    onClose();
  };
  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('message.send')}
      submitLabel={t('message.sendAction')}
      onSubmit={() => void submit().catch(() => undefined)}
      submitting={send.isPending}
      error={send.error}
    >
      <Form form={form} layout="vertical" initialValues={{ locale: 'vi-VN', applicationId: applications[0]?.id }}>
        <Form.Item name="templateCode" label={t('field.template')} rules={[{ required: true }]}>
          <MessageTemplateSelect aria-label={t('field.template')} />
        </Form.Item>
        <Form.Item name="applicationId" label={t('field.application')}>
          <Select
            allowClear
            options={applications.map((a) => ({ value: a.id, label: a.openingTitle ?? a.openingCode ?? a.id }))}
          />
        </Form.Item>
        <Form.Item name="locale" label={t('field.locale')}>
          <Select options={[{ value: 'vi-VN', label: 'Tiếng Việt' }, { value: 'en-US', label: 'English' }]} />
        </Form.Item>
      </Form>
      <Typography.Text type="secondary">{t('message.stubNote')}</Typography.Text>
    </FormDrawer>
  );
}

function FilesTab({ candidate }: { candidate: CandidateView }) {
  const candidateId = candidate.id;
  const [reviewing, setReviewing] = useState<UUID>();
  const canManage = usePermission(P.CANDIDATE_MANAGE);
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const files = useCandidateFiles(candidateId);
  const canSensitive = usePermission(P.CANDIDATE_VIEW_SENSITIVE);
  const [fileType, setFileType] = useState('CV');
  const upload = useRecMutation((f: File) => candidatesApi.upload(candidateId, f, fileType));
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      <PermissionGate anyOf={P.CANDIDATE_MANAGE}>
        <Space>
          <Select
            aria-label={t('field.fileType')}
            value={fileType}
            onChange={setFileType}
            style={{ width: 220 }}
            options={[...FILE_TYPES, ...(canSensitive ? SENSITIVE_FILE_TYPES : [])].map(
              (c) => ({ value: c, label: t(`fileType.${c}`, { defaultValue: c }) }),
            )}
          />
          <Upload
            showUploadList={false}
            beforeUpload={(f) => {
              // Over the global limit: refused here with the server's 413 message, nothing is sent (D-rec-r3-dev4-03).
              if (!feedback.uploadAllowed(f)) return false;
              upload.mutate(f, { onSuccess: () => feedback.created(), onError: feedback.failed });
              return false;
            }}
          >
            <Button icon={<UploadOutlined />} loading={upload.isPending}>
              {t('file.upload')}
            </Button>
          </Upload>
        </Space>
      </PermissionGate>
      <DataTable<FileView>
        data={files.data}
        isLoading={files.isLoading}
        error={files.error}
        columns={[
          { title: t('field.fileName'), dataIndex: 'fileName' },
          { title: t('field.fileType'), dataIndex: 'fileType', render: (v: string) => t(`fileType.${v}`, { defaultValue: v }) },
          {
            title: t('field.parseStatus'),
            dataIndex: 'parseStatus',
            render: (v: string) => (v ? <Tag>{t(`parseStatus.${v}`, { defaultValue: v })}</Tag> : null),
          },
          {
            title: t('field.scanStatus'),
            dataIndex: 'scanStatus',
            render: (v?: string | null) =>
              v ? <Tag color={SCAN_COLOUR[v]}>{t(`scanStatus.${v}`, { defaultValue: v })}</Tag> : null,
          },
          { title: t('field.uploadedAt'), dataIndex: 'uploadedAt', render: (v: string) => formatDateTime(v) },
          {
            title: '',
            key: 'actions',
            render: (_: unknown, f) => (
              <Space>
                {canManage && f.parseStatus === 'PARSED' ? (
                  <Button size="small" type="primary" onClick={() => setReviewing(f.id)}>
                    {t('parse.review')}
                  </Button>
                ) : null}
                <Button
                size="small"
                disabled={!fileOpenable(f)}
                title={fileOpenable(f) ? undefined : t('file.notReady')}
                onClick={() =>
                  void candidatesApi
                    .download(candidateId, f.id)
                    .then((l) => window.open(l.url, '_blank', 'noopener'))
                    .catch(feedback.failed)
                }
              >
                {t('file.download')}
                </Button>
              </Space>
            ),
          },
        ]}
      />
      <ParseReviewDrawer candidate={candidate} fileId={reviewing} onClose={() => setReviewing(undefined)} />
    </Space>
  );
}

function TimelineTab({ candidateId }: { candidateId: UUID }) {
  const { t } = useTranslation(NS);
  const timeline = useCandidateTimeline(candidateId);
  if (timeline.isLoading) return <Skeleton active />;
  if (timeline.error) return <ProblemAlert error={timeline.error} />;
  if (!timeline.data?.length) return <Empty />;
  const colour = (e: TimelineEntry) => (e.kind === 'MESSAGE' ? 'blue' : e.kind === 'FILE' ? 'gray' : 'green');
  return (
    <Timeline
      items={timeline.data.map((e) => ({
        key: `${e.kind}-${e.refId}`,
        color: colour(e),
        children: (
          <div>
            <Typography.Text strong>{t(`timeline.${e.kind}`, { defaultValue: e.kind })}</Typography.Text>
            {' · '}
            <Typography.Text type="secondary">{formatDateTime(e.at)}</Typography.Text>
            <div>
              {e.detail}
              {e.openingTitle ? ` — ${e.openingTitle}` : ''}
              {e.status ? <Tag style={{ marginLeft: 8 }}>{t(`messageStatus.${e.status}`, { defaultValue: e.status })}</Tag> : null}
              {e.reasonCode ? <Tag color="red">{e.reasonCode}</Tag> : null}
            </div>
          </div>
        ),
      }))}
    />
  );
}

function DuplicatesTab({ candidateId }: { candidateId: UUID }) {
  const { t } = useTranslation(NS);
  const feedback = useFeedback();
  const dups = useCandidateDuplicates(candidateId);
  const merge = useRecMutation((mergedId: UUID) => candidatesApi.merge(candidateId, mergedId));
  return (
    <Space direction="vertical" style={{ width: '100%' }}>
      {dups.data && !dups.data.employeeCheckAvailable ? <Alert type="info" showIcon message={t('duplicates.noEmployeeCheck')} /> : null}
      <DataTable<DuplicateView>
        rowKey={(d) => `${d.kind}-${d.candidateId ?? d.employmentId}`}
        data={dups.data?.matches}
        isLoading={dups.isLoading}
        error={dups.error}
        columns={[
          { title: t('field.kind'), dataIndex: 'kind', render: (v: string) => t(`duplicates.kind.${v}`, { defaultValue: v }) },
          {
            title: t('field.fullName'),
            dataIndex: 'fullName',
            render: (v: string, d) =>
              d.candidateId ? (
                <Link to="/recruitment/candidates/$candidateId" params={{ candidateId: d.candidateId }}>
                  {v}
                </Link>
              ) : (
                v
              ),
          },
          { title: t('field.matchedOn'), dataIndex: 'matchedOn', render: (m: string[]) => m.map((x) => <Tag key={x}>{x}</Tag>) },
          {
            title: '',
            key: 'merge',
            render: (_: unknown, d) =>
              d.kind === 'CANDIDATE' && d.candidateId ? (
                <PermissionGate anyOf={P.CANDIDATE_MERGE}>
                  <ConfirmButton
                    size="small"
                    title={t('duplicates.mergeConfirm')}
                    loading={merge.isPending}
                    onConfirm={() => merge.mutateAsync(d.candidateId as UUID).then(() => feedback.done(t('duplicates.merged')), feedback.failed)}
                  >
                    {t('duplicates.merge')}
                  </ConfirmButton>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
    </Space>
  );
}

/** `/recruitment/candidates/$candidateId`: masked profile, applications, files, timeline and duplicates. */
export function CandidateDetailPage({ candidateId }: { candidateId: UUID }) {
  const { t } = useTranslation(NS);
  const label = useCodeLabel();
  const candidate = useCandidate(candidateId);
  const apps = useApplications({ candidateId, limit: 100 });
  const canReveal = usePermission(P.CANDIDATE_VIEW_SENSITIVE);
  const [sending, setSending] = useState(false);

  if (candidate.isLoading) return <Skeleton active />;
  if (candidate.error) return <ProblemAlert error={candidate.error} />;
  const c = candidate.data;
  if (!c) return null;
  const reveal = (field: 'email' | 'phone' | 'idDocNumber') =>
    canReveal ? () => candidatesApi.contact(candidateId).then((v) => v[field] ?? '') : undefined;

  return (
    <div>
      <PageHeader
        title={c.fullName}
        subTitle={<StatusTag status={c.status} labels={{ MERGED: t('candidateStatus.MERGED') }} />}
        breadcrumb={[{ label: t('candidates.title'), to: '/recruitment/candidates' }, { label: c.fullName }]}
        extra={
          <PermissionGate anyOf={P.CANDIDATE_MESSAGE_SEND}>
            <Button icon={<MailOutlined />} onClick={() => setSending(true)}>
              {t('message.send')}
            </Button>
          </PermissionGate>
        }
      />
      {c.mergedIntoId ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 16 }}
          message={<Link to="/recruitment/candidates/$candidateId" params={{ candidateId: c.mergedIntoId }}>{t('candidate.mergedInto')}</Link>}
        />
      ) : null}
      <Card size="small">
        <Tabs
          items={[
            {
              key: 'profile',
              label: t('tab.profile'),
              children: (
                <DescriptionList
                  items={[
                    { label: t('field.email'), value: <MaskedField value={c.emailMasked} onReveal={reveal('email')} /> },
                    { label: t('field.phone'), value: <MaskedField value={c.phoneMasked} onReveal={reveal('phone')} /> },
                    { label: t('field.birthDate'), value: formatDate(c.birthDate) },
                    { label: t('field.nationality'), value: c.nationalityCode },
                    {
                      label: t('field.idDocument'),
                      value: c.idDocType ? <MaskedField value={`${c.idDocType} ${c.idDocMasked ?? ''}`} onReveal={reveal('idDocNumber')} /> : null,
                    },
                    { label: t('field.source'), value: label('source', c.sourceChannel) },
                    { label: t('field.skills'), value: c.skills.map((s) => <Tag key={s}>{s}</Tag>) },
                    { label: t('field.tags'), value: c.tags.map((s) => <Tag key={s}>{s}</Tag>) },
                    {
                      label: t('field.expectedSalary'),
                      value: c.compensationMasked ? t('candidate.compensationMasked') : c.expectedSalaryAmount != null ? `${formatMoney(c.expectedSalaryAmount, c.currencyCode ?? 'VND')} ${c.expectedSalaryBasis ?? ''}` : null,
                    },
                    { label: t('field.noticePeriod'), value: c.noticePeriodDays },
                    { label: t('field.createdAt'), value: formatDateTime(c.createdAt) },
                  ]}
                />
              ),
            },
            {
              key: 'applications',
              label: t('tab.applications'),
              children: (
                <DataTable<ApplicationView>
                  data={apps.data?.items}
                  isLoading={apps.isLoading}
                  error={apps.error}
                  columns={[
                    {
                      title: t('field.opening'),
                      dataIndex: 'openingTitle',
                      render: (v: string, a) => (
                        <Link to="/recruitment/openings/$openingId/board" params={{ openingId: a.openingId }}>
                          {v ?? a.openingCode}
                        </Link>
                      ),
                    },
                    { title: t('field.stage'), dataIndex: 'stage', render: (s: ApplicationView['stage']) => <StageTag stage={s} /> },
                    { title: t('field.status'), dataIndex: 'status', render: (v: string) => label('appStatus', v) },
                    { title: t('field.appliedAt'), dataIndex: 'appliedAt', render: (v: string) => formatDateTime(v) },
                    { title: t('link.column'), key: 'links', render: (_: unknown, a) => <ApplicationLinks application={a} /> },
                  ]}
                />
              ),
            },
            { key: 'files', label: t('tab.files'), children: <FilesTab candidate={c} /> },
            { key: 'timeline', label: t('tab.timeline'), children: <TimelineTab candidateId={candidateId} /> },
            { key: 'duplicates', label: t('tab.duplicates'), children: <DuplicatesTab candidateId={candidateId} /> },
          ]}
        />
      </Card>
      <SendMessageDrawer candidateId={candidateId} applications={apps.data?.items ?? []} open={sending} onClose={() => setSending(false)} />
    </div>
  );
}
