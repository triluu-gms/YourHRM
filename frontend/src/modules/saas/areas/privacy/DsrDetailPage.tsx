import { useState } from 'react';
import { Alert, Button, Card, Form, Input, Modal, Select, Space, Steps, Table, Tag, Typography } from 'antd';
import { DownloadOutlined, ReloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DescriptionList, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { EXPORT_TYPES, privacyApi, type DsrView, type FanoutEntry } from './api';
import { useDsr, useDsrStep } from './queries';
import { CodeLabel, SubjectName, UserName } from './components';
import { DSR_STATUS_COLOURS, DueFlags } from './DsrInboxPage';
import { PRIVACY_NS } from './i18n';

export const VERIFICATION_METHODS = ['ID_DOCUMENT', 'IN_PERSON', 'WORK_EMAIL', 'ESS_SESSION', 'PHONE_CALLBACK'] as const;

const FANOUT_COLOURS: Record<string, string> = {
  PENDING: 'processing',
  FAILED: 'red',
  DONE: 'green',
  RETAINED_LEGAL: 'purple',
  REFUSED: 'orange',
  NOT_APPLICABLE: 'default',
  MANUAL: 'gold',
};

const STEP_OF: Record<string, number> = { RECEIVED: 0, VERIFYING: 1, APPROVED: 2, IN_PROGRESS: 2, COMPLETED: 3, REJECTED: 3 };

type Dialog = 'verify' | 'approve' | 'reject' | 'complete' | null;

/**
 * One data subject request (US-SAAS-042/043): verification, approval or rejection, the per-module fan-out with
 * legal holds, the export archive and completion with evidence.
 */
export function DsrDetailPage({ requestId }: { requestId: UUID }) {
  const { t } = useTranslation(PRIVACY_NS);
  const q = useDsr(requestId);
  const [dialog, setDialog] = useState<Dialog>(null);
  const v = q.data;
  const r = v?.request;
  return (
    <div>
      <PageHeader
        title={t('dsr.detailTitle')}
        breadcrumb={[{ label: t('dsr.title'), to: '/saas/privacy/dsr' }, { label: t('dsr.detailTitle') }]}
        extra={
          r ? (
            <PermissionGate anyOf={P.DSR_MANAGE}>
              {r.status === 'RECEIVED' ? (
                <Button type="primary" onClick={() => setDialog('verify')}>
                  {t('dsr.verify')}
                </Button>
              ) : null}
              {r.status === 'VERIFYING' ? (
                <Button type="primary" onClick={() => setDialog('approve')}>
                  {t('dsr.approve')}
                </Button>
              ) : null}
              {r.status === 'RECEIVED' || r.status === 'VERIFYING' ? (
                <Button danger onClick={() => setDialog('reject')}>
                  {t('dsr.reject')}
                </Button>
              ) : null}
              {r.status === 'APPROVED' || r.status === 'IN_PROGRESS' ? (
                <Button type="primary" disabled={!v?.handlersFinished} title={v?.handlersFinished ? undefined : t('dsr.waitHandlers')} onClick={() => setDialog('complete')}>
                  {t('dsr.complete')}
                </Button>
              ) : null}
            </PermissionGate>
          ) : null
        }
      />
      <ProblemAlert error={q.error} style={{ marginBottom: 12 }} />
      {v && r ? (
        <Space direction="vertical" style={{ width: '100%' }} size={16}>
          {v.overdue ? <Alert type="error" showIcon message={t('dsr.overdueAlert', { due: formatDateTime(r.dueAt) })} /> : null}
          {v.dueSoon ? <Alert type="warning" showIcon message={t('dsr.dueSoonAlert', { due: formatDateTime(r.dueAt) })} /> : null}
          <Steps
            size="small"
            current={STEP_OF[r.status] ?? 0}
            status={r.status === 'REJECTED' ? 'error' : r.status === 'COMPLETED' ? 'finish' : 'process'}
            items={[
              { title: t('dsrStep.received') },
              { title: t('dsrStep.verified') },
              { title: t('dsrStep.approved') },
              { title: r.status === 'REJECTED' ? t('dsrStatus.REJECTED') : t('dsrStep.completed') },
            ]}
          />
          <DescriptionList
            items={[
              { label: t('dsr.subject'), value: <SubjectName subjectType={r.subjectType} subjectId={r.subjectId} /> },
              { label: t('dsr.type'), value: <CodeLabel group="dsrType" code={r.requestType} /> },
              { label: t('field.status'), value: <CodeLabel group="dsrStatus" code={r.status} color={DSR_STATUS_COLOURS[r.status] ?? 'default'} /> },
              { label: t('dsr.channel'), value: <CodeLabel group="channel" code={r.channel} /> },
              { label: t('dsr.receivedAt'), value: formatDateTime(r.receivedAt) },
              { label: t('dsr.dueAt'), value: <DueFlags view={v} /> },
              { label: t('dsr.deadlineDays'), value: r.deadlineDays != null ? t('dsr.days', { count: r.deadlineDays }) : null },
              { label: t('consent.purpose'), value: r.purposeCode, hideEmpty: true },
              { label: t('dsr.description'), value: r.description, span: 3 },
              { label: t('dsr.verification'), value: r.verificationMethod ? <CodeLabel group="verification" code={r.verificationMethod} /> : null },
              { label: t('dsr.verifiedAt'), value: formatDateTime(r.verifiedAt) },
              { label: t('dsr.decidedBy'), value: r.decidedBy ? <UserName id={r.decidedBy} /> : null },
              { label: t('dsr.decidedAt'), value: formatDateTime(r.decidedAt) },
              { label: t('dsr.decisionNote'), value: r.decisionNote, span: 3 },
              { label: t('dsr.completedAt'), value: formatDateTime(r.completedAt), hideEmpty: true },
            ]}
          />
          <FanoutCard view={v} onRefresh={() => void q.refetch()} refreshing={q.isFetching} />
          {EXPORT_TYPES.includes(r.requestType) ? <ExportCard view={v} /> : null}
          <Card size="small" title={t('dsr.legalHolds')}>
            {v.legalHolds.length === 0 ? (
              <Typography.Text type="secondary">{t('dsr.noLegalHolds')}</Typography.Text>
            ) : (
              <ul style={{ margin: 0, paddingLeft: 18 }}>
                {v.legalHolds.map((h) => (
                  <li key={h}>{h}</li>
                ))}
              </ul>
            )}
          </Card>
          {r.evidence && r.evidence.length > 0 ? (
            <Card size="small" title={t('dsr.evidence')}>
              {r.evidence.map((e, i) => (
                <div key={i} style={{ marginBottom: 8 }}>
                  <Tag>{t(`evidenceKind.${e.kind ?? 'OTHER'}`, { defaultValue: e.kind ?? '' })}</Tag> {formatDateTime(e.at)} · {e.note}
                  {e.references && e.references.length > 0 ? (
                    <div>
                      {t('dsr.references')}: {e.references.join(', ')}
                    </div>
                  ) : null}
                  {e.exportSha256 ? (
                    <div>
                      <Typography.Text type="secondary">SHA-256: {e.exportSha256}</Typography.Text>
                    </div>
                  ) : null}
                </div>
              ))}
            </Card>
          ) : null}
        </Space>
      ) : null}
      {dialog && r ? <StepDialog id={r.id} dialog={dialog} onClose={() => setDialog(null)} /> : null}
    </div>
  );
}

function FanoutCard({ view, onRefresh, refreshing }: { view: DsrView; onRefresh: () => void; refreshing: boolean }) {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const { retry } = useDsrStep(view.request.id);
  const entries = Object.entries(view.request.fanoutStatus ?? {}).map(([module, e]) => ({ module, ...e }));
  const failed = entries.filter((e) => e.status === 'FAILED');
  return (
    <Card
      size="small"
      title={t('dsr.fanout')}
      extra={
        <Space size={8}>
          {failed.length > 0 ? (
            <PermissionGate anyOf={P.DSR_MANAGE}>
              <Button
                size="small"
                type="primary"
                icon={<ReloadOutlined />}
                loading={retry.isPending}
                onClick={() => retry.mutateAsync().then(() => feedback.done(t('dsr.retrySent')), feedback.failed)}
              >
                {t('dsr.retryFailed')}
              </Button>
            </PermissionGate>
          ) : null}
          <Button size="small" icon={<ReloadOutlined />} loading={refreshing} onClick={onRefresh}>
            {t('dsr.refresh')}
          </Button>
        </Space>
      }
    >
      {failed.length > 0 ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('dsr.failedModules', { modules: failed.map((f) => t(`module.${f.module}`, { defaultValue: f.module })).join(', ') })} description={t('dsr.failedHint')} />
      ) : null}
      {entries.length === 0 ? (
        <Typography.Text type="secondary">{t('dsr.noFanout')}</Typography.Text>
      ) : (
        <Table<FanoutEntry & { module: string }>
          size="small"
          rowKey="module"
          pagination={false}
          dataSource={entries}
          columns={[
            { title: t('field.module'), dataIndex: 'module', render: (m: string) => <CodeLabel group="module" code={m} /> },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <CodeLabel group="fanoutStatus" code={s} color={FANOUT_COLOURS[s] ?? 'default'} /> },
            { title: t('dsr.attempts'), dataIndex: 'attempts', render: (a?: number | null) => a ?? '—' },
            { title: t('dsr.mode'), dataIndex: 'mode', render: (m?: string | null) => <CodeLabel group="eraseMode" code={m} /> },
            { title: t('dsr.retainedUntil'), dataIndex: 'retainedUntil', render: (d?: string | null) => formatDate(d) || '—' },
            { title: t('dsr.reasonOrError'), key: 'reason', render: (_, e) => e.error ?? e.reason ?? '—' },
            { title: t('dsr.answeredAt'), dataIndex: 'at', render: (a?: string | null) => formatDateTime(a) || '—' },
          ]}
        />
      )}
    </Card>
  );
}

function ExportCard({ view }: { view: DsrView }) {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const [busy, setBusy] = useState(false);
  const r = view.request;
  const fetchLink = async () => {
    setBusy(true);
    try {
      const link = await privacyApi.dsrExport(r.id);
      window.open(link.url, '_blank', 'noopener');
    } catch (e) {
      feedback.failed(e);
    } finally {
      setBusy(false);
    }
  };
  return (
    <Card size="small" title={t('dsr.exportArchive')}>
      {r.exportObjectKey ? (
        <Space direction="vertical">
          <PermissionGate anyOf={P.DSR_MANAGE} fallback={<Typography.Text type="secondary">{t('dsr.exportNoPermission')}</Typography.Text>}>
            <Button icon={<DownloadOutlined />} loading={busy} onClick={() => void fetchLink()}>
              {t('dsr.downloadExport')}
            </Button>
          </PermissionGate>
          {r.exportSha256 ? <Typography.Text type="secondary">SHA-256: {r.exportSha256}</Typography.Text> : null}
          <Typography.Text type="secondary">{t('dsr.exportHint')}</Typography.Text>
        </Space>
      ) : (
        <Typography.Text type="secondary">{t('dsr.exportPending')}</Typography.Text>
      )}
    </Card>
  );
}

function StepDialog({ id, dialog, onClose }: { id: UUID; dialog: Exclude<Dialog, null>; onClose: () => void }) {
  const { t } = useTranslation(PRIVACY_NS);
  const feedback = useFeedback();
  const steps = useDsrStep(id);
  const [form] = Form.useForm();
  const m = steps[dialog];
  const submit = async () => {
    const v = (await form.validateFields()) as { method?: string; note?: string; references?: string[] };
    try {
      if (dialog === 'verify') await steps.verify.mutateAsync(v.method as string);
      else if (dialog === 'approve') await steps.approve.mutateAsync(v.note || null);
      else if (dialog === 'reject') await steps.reject.mutateAsync(v.note as string);
      else await steps.complete.mutateAsync({ note: v.note as string, references: v.references?.length ? v.references : null });
      feedback.done();
      onClose();
    } catch {
      // shown in the dialog
    }
  };
  return (
    <Modal
      open
      title={t(`dsr.${dialog}Title`)}
      okText={t(`dsr.${dialog}`)}
      okButtonProps={{ danger: dialog === 'reject', loading: m.isPending }}
      cancelText={t('stepUp.cancel')}
      onOk={() => void submit()}
      onCancel={onClose}
      destroyOnHidden
    >
      <ProblemAlert error={m.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical">
        {dialog === 'verify' ? (
          <Form.Item name="method" label={t('dsr.verification')} rules={[{ required: true, message: t('dsr.methodRequired') }]}>
            <Select options={VERIFICATION_METHODS.map((x) => ({ value: x, label: t(`verification.${x}`) }))} />
          </Form.Item>
        ) : null}
        {dialog === 'approve' ? <Typography.Paragraph type="secondary">{t('dsr.approveHint')}</Typography.Paragraph> : null}
        {dialog !== 'verify' ? (
          <Form.Item
            name="note"
            label={dialog === 'complete' ? t('dsr.evidenceNote') : dialog === 'reject' ? t('dsr.rejectReason') : t('dsr.note')}
            rules={dialog === 'approve' ? [] : [{ required: true, whitespace: true, message: t('dsr.noteRequired') }]}
          >
            <Input.TextArea rows={4} />
          </Form.Item>
        ) : null}
        {dialog === 'complete' ? (
          <Form.Item name="references" label={t('dsr.references')} extra={t('dsr.referencesHint')}>
            <Select mode="tags" open={false} />
          </Form.Item>
        ) : null}
      </Form>
    </Modal>
  );
}
