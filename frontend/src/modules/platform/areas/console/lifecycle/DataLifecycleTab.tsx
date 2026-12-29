import { useState } from 'react';
import { Alert, Button, Card, Form, Input, InputNumber, Modal, Select, Space, Statistic, Tag, Typography } from 'antd';
import { useTranslation } from 'react-i18next';
import { DataTable, DescriptionList } from '@/shared/components';
import { formatDate, formatDateTime, formatNumber } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { usePlatformOperator, usePlatformRole } from '../session';
import { ConsoleProblem, ConsoleRoles, ReasonModal, useConsoleFeedback } from '../common';
import type { ExportPassphrase, LegalHold, OperatorHoldRequest, PurgeRun, TenantExport } from './api';
import {
  useApprovePurge,
  useCancelPurge,
  useFootprint,
  useOperatorLink,
  useOperatorPassphrase,
  useOperatorPlaceHold,
  useOperatorReleaseHold,
  useOperatorRequestExport,
  usePlanPurge,
  usePurgeRuns,
  useSetRetention,
  useTenantExports,
  useTenantHolds,
} from './queries';

export const EXPORT_COLOURS: Record<string, string> = { REQUESTED: 'gold', RUNNING: 'blue', READY: 'green', FAILED: 'red', EXPIRED: 'default' };
export const PURGE_COLOURS: Record<string, string> = { PLANNED: 'gold', RUNNING: 'blue', COMPLETED: 'green', FAILED: 'red', CANCELLED: 'default' };

type Pending = { kind: 'request' } | { kind: 'link' | 'passphrase'; exportId: string } | { kind: 'plan' } | { kind: 'cancel' | 'approve'; runId: string } | { kind: 'release'; holdId: string };

/**
 * Data lifecycle of one tenant in the back-office (P8; BR-SAAS-018/019, BR-SAAS-082): retention after termination
 * (COMMERCIAL_ADMIN), full exports with an audited link / passphrase hand-over (PLATFORM_OPS, reason required, D-dev2-05),
 * legal holds (a TENANT hold stops the purge), the data footprint and the purge run planned by one operator and
 * approved by another inside the purge window (naming the window's change ticket, D-dev2-11), with its certificate.
 */
export function DataLifecycleTab({ tenantId }: { tenantId: string }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const me = usePlatformOperator();
  const ops = usePlatformRole(...ConsoleRoles.OPS);
  const commercial = usePlatformRole(...ConsoleRoles.COMMERCIAL);
  const exports = useTenantExports(tenantId);
  const holds = useTenantHolds(tenantId);
  const footprint = useFootprint(tenantId, ops);
  const runs = usePurgeRuns(tenantId, ops);
  const requestExport = useOperatorRequestExport(tenantId);
  const link = useOperatorLink(tenantId);
  const passphrase = useOperatorPassphrase(tenantId);
  const plan = usePlanPurge(tenantId);
  const approve = useApprovePurge(tenantId);
  const cancel = useCancelPurge(tenantId);
  const release = useOperatorReleaseHold(tenantId);
  const [pending, setPending] = useState<Pending | null>(null);
  const [secret, setSecret] = useState<ExportPassphrase | null>(null);
  const [placing, setPlacing] = useState(false);
  const [certificate, setCertificate] = useState<PurgeRun | null>(null);

  const mutationOf = (p: Pending | null) =>
    p?.kind === 'request' ? requestExport : p?.kind === 'link' ? link : p?.kind === 'passphrase' ? passphrase : p?.kind === 'plan' ? plan : p?.kind === 'cancel' ? cancel : p?.kind === 'approve' ? approve : release;
  const active = mutationOf(pending);

  const submit = async (reason: string) => {
    if (!pending) return;
    try {
      switch (pending.kind) {
        case 'request':
          await requestExport.mutateAsync(reason);
          feedback.done(t('lifecycle.exportRequested'));
          break;
        case 'link': {
          const l = await link.mutateAsync({ exportId: pending.exportId, reason });
          window.open(l.url, '_blank', 'noopener');
          feedback.done(t('lifecycle.linkIssued'));
          break;
        }
        case 'passphrase':
          setSecret(await passphrase.mutateAsync({ exportId: pending.exportId, reason }));
          break;
        case 'plan':
          await plan.mutateAsync(reason);
          feedback.done(t('lifecycle.purgePlanned'));
          break;
        case 'approve':
          await approve.mutateAsync({ runId: pending.runId, ticket: reason });
          feedback.done(t('lifecycle.purgeApproved'));
          break;
        case 'cancel':
          await cancel.mutateAsync({ runId: pending.runId, reason });
          feedback.done(t('lifecycle.purgeCancelled'));
          break;
        case 'release':
          await release.mutateAsync({ holdId: pending.holdId, reason });
          feedback.done(t('lifecycle.holdReleased'));
          break;
      }
      setPending(null);
    } catch {
      // shown in the modal
    }
  };

  const fp = footprint.data;
  return (
    <Space direction="vertical" size={16} style={{ width: '100%' }}>
      <RetentionCard tenantId={tenantId} editable={commercial} dates={fp?.tenant} />

      <Card
        size="small"
        title={t('lifecycle.exports')}
        extra={
          ops ? (
            <Button onClick={() => setPending({ kind: 'request' })}>{t('lifecycle.requestExport')}</Button>
          ) : null
        }
      >
        <DataTable<TenantExport>
          data={exports.data}
          isLoading={exports.isLoading}
          error={exports.error}
          columns={[
            { title: t('lifecycle.requestedAt'), dataIndex: 'requestedAt', render: (v: string) => formatDateTime(v) },
            { title: t('lifecycle.trigger'), dataIndex: 'triggerType', render: (v: string) => t(`lifecycle.triggerType.${v}`, { defaultValue: v }) },
            { title: t('lifecycle.status'), dataIndex: 'status', render: (s: string) => <Tag color={EXPORT_COLOURS[s] ?? 'default'}>{t(`lifecycle.exportStatus.${s}`, { defaultValue: s })}</Tag> },
            { title: t('lifecycle.dueAt'), dataIndex: 'dueAt', render: (v: string) => formatDateTime(v) },
            { title: t('lifecycle.rows'), dataIndex: 'rowCount', render: (v?: number | null) => formatNumber(v) },
            { title: t('lifecycle.expiresAt'), dataIndex: 'expiresAt', render: (v?: string | null) => formatDateTime(v) },
            { title: t('lifecycle.downloads'), dataIndex: 'downloadCount' },
            {
              key: 'actions',
              render: (_, e) =>
                ops && e.status === 'READY' ? (
                  <Space>
                    <Button size="small" onClick={() => setPending({ kind: 'link', exportId: e.id })}>
                      {t('lifecycle.link')}
                    </Button>
                    <Button size="small" onClick={() => setPending({ kind: 'passphrase', exportId: e.id })}>
                      {t('lifecycle.passphrase')}
                    </Button>
                  </Space>
                ) : e.status === 'FAILED' && e.error ? (
                  <Typography.Text type="danger">{e.error}</Typography.Text>
                ) : null,
            },
          ]}
        />
      </Card>

      <Card size="small" title={t('lifecycle.holds')} extra={ops ? <Button onClick={() => setPlacing(true)}>{t('lifecycle.placeHold')}</Button> : null}>
        <DataTable<LegalHold>
          data={holds.data}
          isLoading={holds.isLoading}
          error={holds.error}
          columns={[
            { title: t('lifecycle.scope'), dataIndex: 'scope', render: (s: string) => <Tag color={s === 'TENANT' ? 'red' : 'blue'}>{t(`lifecycle.holdScope.${s}`, { defaultValue: s })}</Tag> },
            { title: t('lifecycle.target'), key: 'target', render: (_, h) => h.dataCategory ?? h.subjectId ?? '—' },
            { title: t('field.reason'), dataIndex: 'reason' },
            { title: t('lifecycle.reference'), dataIndex: 'reference', render: (v?: string | null) => v ?? '—' },
            { title: t('lifecycle.placedAt'), dataIndex: 'placedAt', render: (v: string) => formatDateTime(v) },
            { title: t('lifecycle.releasedAt'), dataIndex: 'releasedAt', render: (v?: string | null) => (v ? formatDateTime(v) : <Tag color="green">{t('lifecycle.active')}</Tag>) },
            {
              key: 'actions',
              render: (_, h) =>
                ops && !h.releasedAt ? (
                  <Button size="small" onClick={() => setPending({ kind: 'release', holdId: h.id })}>
                    {t('lifecycle.release')}
                  </Button>
                ) : null,
            },
          ]}
        />
      </Card>

      {ops ? (
        <Card size="small" title={t('lifecycle.purge')} extra={<Button danger onClick={() => setPending({ kind: 'plan' })}>{t('lifecycle.planPurge')}</Button>}>
          {footprint.error ? <ConsoleProblem error={footprint.error} style={{ marginBottom: 12 }} /> : null}
          {fp ? (
            <Space direction="vertical" style={{ width: '100%' }}>
              <Space size={32} wrap>
                <Statistic title={t('lifecycle.purgeableRows')} value={formatNumber(fp.purgeableRows)} />
                <Statistic title={t('lifecycle.retainedRows')} value={formatNumber(fp.retainedRows)} />
                <Statistic title={t('lifecycle.window')} value={fp.purgeWindowOpen ? t('lifecycle.windowOpen') : t('lifecycle.windowClosed')} />
              </Space>
              {fp.legalHold ? <Alert type="error" showIcon message={t('lifecycle.legalHoldBlocks')} /> : null}
              <Typography.Text type="secondary">{t('lifecycle.purgeHint')}</Typography.Text>
            </Space>
          ) : null}
          <DataTable<PurgeRun>
            data={runs.data}
            isLoading={runs.isLoading}
            error={runs.error}
            columns={[
              { title: t('lifecycle.plannedAt'), dataIndex: 'plannedAt', render: (v: string) => formatDateTime(v) },
              { title: t('lifecycle.status'), dataIndex: 'status', render: (s: string) => <Tag color={PURGE_COLOURS[s] ?? 'default'}>{t(`lifecycle.purgeStatus.${s}`, { defaultValue: s })}</Tag> },
              { title: t('field.reason'), dataIndex: 'reason' },
              { title: t('lifecycle.deletedRows'), dataIndex: 'totalDeleted', render: (n: number) => formatNumber(n) },
              { title: t('lifecycle.finishedAt'), dataIndex: 'finishedAt', render: (v?: string | null) => formatDateTime(v) },
              {
                key: 'actions',
                render: (_, r) => (
                  <Space>
                    {r.status === 'PLANNED' && r.plannedBy !== me.operatorId ? (
                      <Button size="small" type="primary" danger onClick={() => setPending({ kind: 'approve', runId: r.id })}>
                        {t('lifecycle.approve')}
                      </Button>
                    ) : null}
                    {r.status === 'PLANNED' && r.plannedBy === me.operatorId ? <Typography.Text type="secondary">{t('lifecycle.awaitingSecond')}</Typography.Text> : null}
                    {r.status === 'PLANNED' ? (
                      <Button size="small" onClick={() => setPending({ kind: 'cancel', runId: r.id })}>
                        {t('lifecycle.cancel')}
                      </Button>
                    ) : null}
                    {r.certificate ? (
                      <Button size="small" onClick={() => setCertificate(r)}>
                        {t('lifecycle.certificate')}
                      </Button>
                    ) : null}
                  </Space>
                ),
              },
            ]}
          />
        </Card>
      ) : null}

      <ReasonModal
        key={pending ? `${pending.kind}-${'runId' in pending ? pending.runId : 'exportId' in pending ? pending.exportId : ''}` : 'closed'}
        open={!!pending}
        title={pending ? t(`lifecycle.reasonTitle.${pending.kind}`) : ''}
        danger={pending?.kind === 'plan' || pending?.kind === 'approve'}
        label={pending?.kind === 'approve' ? t('lifecycle.windowTicket') : undefined}
        onCancel={() => {
          setPending(null);
          active.reset();
        }}
        onSubmit={(r) => void submit(r)}
        submitting={active.isPending}
        error={active.error}
      >
        {pending?.kind === 'plan' ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('lifecycle.planWarning')} /> : null}
        {pending?.kind === 'approve' ? <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('lifecycle.approveWarning')} /> : null}
      </ReasonModal>
      <Modal open={!!secret} title={t('lifecycle.passphrase')} footer={null} onCancel={() => setSecret(null)} destroyOnHidden>
        {secret ? (
          <Space direction="vertical">
            <Typography.Text code copyable>
              {secret.passphrase}
            </Typography.Text>
            <Typography.Text code copyable>
              {secret.decryptCommand}
            </Typography.Text>
          </Space>
        ) : null}
      </Modal>
      <Modal open={!!certificate} width={760} title={t('lifecycle.certificate')} footer={null} onCancel={() => setCertificate(null)} destroyOnHidden>
        {certificate ? (
          <Space direction="vertical" style={{ width: '100%' }}>
            <Typography.Text>
              SHA-256: <Typography.Text code copyable>{certificate.certificateSha256}</Typography.Text>
            </Typography.Text>
            <pre style={{ maxHeight: 420, overflow: 'auto', fontSize: 12 }}>{pretty(certificate.certificate)}</pre>
          </Space>
        ) : null}
      </Modal>
      {placing ? <PlaceHoldModal tenantId={tenantId} onClose={() => setPlacing(false)} /> : null}
    </Space>
  );
}

function pretty(json?: string | null): string {
  if (!json) return '';
  try {
    return JSON.stringify(JSON.parse(json), null, 2);
  } catch {
    return json;
  }
}

function RetentionCard({ tenantId, editable, dates }: { tenantId: string; editable: boolean; dates?: { state: string; terminatedAt?: string | null; purgeDueAt?: string | null; purgedAt?: string | null; retentionDays?: number | null } }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const save = useSetRetention(tenantId);
  const [days, setDays] = useState<number | null | undefined>(undefined);
  const value = days === undefined ? (dates?.retentionDays ?? null) : days;
  const submit = async () => {
    try {
      await save.mutateAsync(value);
      feedback.done(t('lifecycle.retentionSaved'));
      setDays(undefined);
    } catch (e) {
      feedback.failed(e);
    }
  };
  return (
    <Card size="small" title={t('lifecycle.retention')}>
      {dates ? (
        <DescriptionList
          column={4}
          items={[
            { label: t('lifecycle.terminatedAt'), value: formatDate(dates.terminatedAt) },
            { label: t('lifecycle.purgeDueAt'), value: formatDate(dates.purgeDueAt) },
            { label: t('lifecycle.purgedAt'), value: formatDate(dates.purgedAt) },
            { label: t('lifecycle.retentionDays'), value: dates.retentionDays ?? t('lifecycle.defaultDays') },
          ]}
        />
      ) : null}
      {editable ? (
        <Space style={{ marginTop: 8 }}>
          <InputNumber aria-label={t('lifecycle.retentionDays')} min={0} max={3650} value={value} onChange={(v) => setDays(v ?? null)} />
          <Button onClick={() => void submit()} loading={save.isPending}>
            {t('action.save')}
          </Button>
        </Space>
      ) : null}
    </Card>
  );
}

function PlaceHoldModal({ tenantId, onClose }: { tenantId: string; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const place = useOperatorPlaceHold(tenantId);
  const [form] = Form.useForm<OperatorHoldRequest>();
  const scope = Form.useWatch('scope', form);
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await place.mutateAsync({
        scope: v.scope,
        dataCategory: v.scope === 'CATEGORY' ? v.dataCategory?.trim() : null,
        subjectType: v.scope === 'SUBJECT' ? 'PERSON' : null,
        subjectId: v.scope === 'SUBJECT' ? v.subjectId?.trim() : null,
        reason: v.reason.trim(),
        reference: v.reference?.trim() || null,
      });
      feedback.done(t('lifecycle.holdPlaced'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('lifecycle.placeHold')} onCancel={onClose} onOk={() => void submit()} confirmLoading={place.isPending} okText={t('lifecycle.placeHold')} destroyOnHidden>
      {place.error ? <ConsoleProblem error={place.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ scope: 'TENANT' }}>
        <Form.Item name="scope" label={t('lifecycle.scope')} rules={[{ required: true }]}>
          <Select options={(['TENANT', 'CATEGORY', 'SUBJECT'] as const).map((s) => ({ value: s, label: t(`lifecycle.holdScope.${s}`) }))} />
        </Form.Item>
        {scope === 'CATEGORY' ? (
          <Form.Item name="dataCategory" label={t('lifecycle.category')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
        ) : null}
        {scope === 'SUBJECT' ? (
          <Form.Item name="subjectId" label={t('lifecycle.subjectId')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
        ) : null}
        <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true, message: t('validation.reason') }]}>
          <Input.TextArea rows={3} maxLength={500} />
        </Form.Item>
        <Form.Item name="reference" label={t('lifecycle.reference')}>
          <Input maxLength={200} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
