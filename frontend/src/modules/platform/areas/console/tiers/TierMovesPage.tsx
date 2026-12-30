import { useState } from 'react';
import { Button, Card, Checkbox, Form, Input, InputNumber, Modal, Select, Space, Tag, Typography } from 'antd';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import { CONSOLE_NS } from '../i18n';
import { ConsoleProblem, ReasonModal, TenantPicker, useConsoleFeedback } from '../common';
import { parseCounts, tierApi, useClusters, useTierMoves, useTierMutation, type Cluster, type ClusterKind, type ClusterStatus, type TierMove } from './api';

const MOVE_COLOURS: Record<string, string> = { PLANNED: 'blue', FROZEN: 'orange', VERIFIED: 'purple', DONE: 'green', ROLLED_BACK: 'default', CANCELLED: 'default' };
const CLUSTER_STATUSES: ClusterStatus[] = ['ACTIVE', 'DRAINING', 'RETIRED'];
const OPEN: string[] = ['PLANNED', 'FROZEN', 'VERIFIED'];

/** `2027-03-01T22:00` typed in Vietnam time as an instant. */
export const vnLocalToInstant = (local: string) => new Date(`${local}:00+07:00`).toISOString();

/**
 * Clusters and tier moves (PLATFORM_OPS; BR-SAAS-022, ADR-0036): the cluster registry and the step-by-step move of a
 * tenant between clusters — plan (a real move needs a rehearsal within 30 days, never in the payroll window),
 * freeze (read-only, downtime clock), verify the row counts of both sides after the runbook copy, switch, or roll back.
 */
export function TierMovesPage() {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const clusters = useClusters();
  const moves = useTierMoves();
  const [registering, setRegistering] = useState(false);
  const [planning, setPlanning] = useState(false);
  const [verifying, setVerifying] = useState<TierMove | null>(null);
  const [switching, setSwitching] = useState<TierMove | null>(null);
  const [rolling, setRolling] = useState<TierMove | null>(null);

  const setStatus = useTierMutation(({ id, status }: { id: string; status: ClusterStatus }) => tierApi.clusterStatus(id, status));
  const freeze = useTierMutation((id: UUID) => tierApi.freeze(id));
  const rollBack = useTierMutation(({ id, note }: { id: UUID; note: string }) => tierApi.rollBack(id, note));

  const run = async (p: Promise<unknown>, done: string) => {
    try {
      await p;
      feedback.done(done);
    } catch (e) {
      feedback.failed(e);
    }
  };

  const actions = (m: TierMove) => (
    <Space size="small">
      {m.status === 'PLANNED' && !m.rehearsal ? (
        <Button size="small" onClick={() => void run(freeze.mutateAsync(m.id), t('tiers.frozen'))}>
          {t('tiers.freeze')}
        </Button>
      ) : null}
      {(m.status === 'PLANNED' && m.rehearsal) || m.status === 'FROZEN' ? (
        <Button size="small" onClick={() => setVerifying(m)}>
          {t('tiers.verify')}
        </Button>
      ) : null}
      {m.status === 'VERIFIED' ? (
        <Button size="small" type="primary" onClick={() => setSwitching(m)}>
          {t('tiers.switch')}
        </Button>
      ) : null}
      {OPEN.includes(m.status) ? (
        <Button size="small" danger onClick={() => setRolling(m)}>
          {t('tiers.rollBack')}
        </Button>
      ) : null}
    </Space>
  );

  return (
    <div>
      <PageHeader
        title={t('tiers.title')}
        subTitle={t('tiers.subTitle')}
        extra={
          <Space>
            <Button onClick={() => setRegistering(true)}>{t('tiers.registerCluster')}</Button>
            <Button type="primary" onClick={() => setPlanning(true)}>
              {t('tiers.plan')}
            </Button>
          </Space>
        }
      />
      <Space direction="vertical" size={16} style={{ width: '100%' }}>
        <Card size="small" title={t('tiers.clusters')}>
          <DataTable<Cluster>
            rowKey="id"
            data={clusters.data}
            isLoading={clusters.isLoading}
            error={clusters.error}
            columns={[
              { title: t('tiers.cluster'), dataIndex: 'id' },
              { title: t('tiers.kind'), dataIndex: 'kind', render: (k: string) => <Tag>{t(`tiers.kindValue.${k}`, { defaultValue: k })}</Tag> },
              { title: t('tiers.region'), dataIndex: 'region' },
              { title: t('tiers.tenants'), dataIndex: 'tenants', render: (n: number) => formatNumber(n) },
              { title: t('tiers.capacity'), dataIndex: 'capacityEmployees', render: (n?: number | null) => formatNumber(n) },
              {
                title: t('tiers.status'),
                dataIndex: 'status',
                render: (s: ClusterStatus, c) => (
                  <Select<ClusterStatus>
                    size="small"
                    aria-label={t('tiers.clusterStatus', { id: c.id })}
                    value={s}
                    style={{ width: 140 }}
                    onChange={(v) => void run(setStatus.mutateAsync({ id: c.id, status: v }), t('tiers.saved'))}
                    options={CLUSTER_STATUSES.map((x) => ({ value: x, label: t(`tiers.clusterStatusValue.${x}`) }))}
                  />
                ),
              },
            ]}
          />
        </Card>
        <Card size="small" title={t('tiers.moves')}>
          <DataTable<TierMove>
            data={moves.data}
            isLoading={moves.isLoading}
            error={moves.error}
            columns={[
              {
                title: t('tiers.tenant'),
                dataIndex: 'tenantId',
                render: (id: string) => (
                  <Link to="/platform/tenants/$tenantId" params={{ tenantId: id }}>
                    {id.slice(-12)}
                  </Link>
                ),
              },
              { title: t('tiers.route'), key: 'route', render: (_, m) => `${m.fromCluster} (${m.fromTier}) → ${m.toCluster} (${m.toTier})` },
              { title: t('tiers.kindOfMove'), dataIndex: 'rehearsal', render: (r: boolean) => (r ? <Tag color="cyan">{t('tiers.rehearsal')}</Tag> : <Tag color="red">{t('tiers.real')}</Tag>) },
              { title: t('tiers.status'), dataIndex: 'status', render: (s: string) => <Tag color={MOVE_COLOURS[s] ?? 'default'}>{t(`tiers.moveStatus.${s}`, { defaultValue: s })}</Tag> },
              { title: t('tiers.plannedStart'), dataIndex: 'plannedStart', render: (v: string) => formatDateTime(v) },
              {
                title: t('tiers.downtime'),
                key: 'downtime',
                render: (_, m) =>
                  m.downtimeMinutes == null ? (
                    `≤ ${m.maxDowntimeMinutes}′`
                  ) : (
                    <Tag color={m.withinWindow ? 'green' : 'red'}>
                      {m.downtimeMinutes}′ / {m.maxDowntimeMinutes}′
                    </Tag>
                  ),
              },
              { key: 'actions', render: (_, m) => actions(m) },
            ]}
          />
        </Card>
      </Space>
      {registering ? <RegisterClusterModal onClose={() => setRegistering(false)} /> : null}
      {planning ? <PlanMoveModal clusters={clusters.data ?? []} onClose={() => setPlanning(false)} /> : null}
      {verifying ? <VerifyModal move={verifying} onClose={() => setVerifying(null)} /> : null}
      {switching ? <SwitchModal move={switching} onClose={() => setSwitching(null)} /> : null}
      <ReasonModal
        key={rolling?.id ?? 'none'}
        open={!!rolling}
        danger
        title={t('tiers.rollBackTitle')}
        okText={t('tiers.rollBack')}
        label={t('tiers.note')}
        onCancel={() => setRolling(null)}
        onSubmit={(note) => {
          if (!rolling) return;
          void rollBack
            .mutateAsync({ id: rolling.id, note })
            .then(() => {
              feedback.done(t('tiers.rolledBack'));
              setRolling(null);
            })
            .catch(() => undefined);
        }}
        submitting={rollBack.isPending}
        error={rollBack.error}
      >
        {t('tiers.rollBackHint')}
      </ReasonModal>
    </div>
  );
}

function RegisterClusterModal({ onClose }: { onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const [form] = Form.useForm<{ id: string; kind: ClusterKind; capacityEmployees?: number; description?: string }>();
  const register = useTierMutation(tierApi.registerCluster);
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await register.mutateAsync({ id: v.id.trim(), kind: v.kind, capacityEmployees: v.capacityEmployees ?? null, description: v.description ?? null });
      feedback.done(t('tiers.saved'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('tiers.registerCluster')} onCancel={onClose} onOk={() => void submit()} okButtonProps={{ loading: register.isPending }} okText={t('tiers.save')}>
      <ConsoleProblem error={register.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical" name="register-cluster" initialValues={{ kind: 'POOL' }}>
        <Form.Item name="id" label={t('tiers.cluster')} rules={[{ required: true, pattern: /^[a-z0-9][a-z0-9-]{1,62}$/, message: t('tiers.clusterRule') }]}>
          <Input placeholder="vn-pool-2" />
        </Form.Item>
        <Form.Item name="kind" label={t('tiers.kind')} rules={[{ required: true }]}>
          <Select options={(['POOL', 'DEDICATED'] as const).map((k) => ({ value: k, label: t(`tiers.kindValue.${k}`) }))} />
        </Form.Item>
        <Form.Item name="capacityEmployees" label={t('tiers.capacity')}>
          <InputNumber min={1} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="description" label={t('tiers.description')}>
          <Input />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function PlanMoveModal({ clusters, onClose }: { clusters: Cluster[]; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const [form] = Form.useForm<{ tenantId: UUID; toCluster: string; plannedStart: string; rehearsal: boolean; maxDowntimeMinutes?: number; reason: string; runbookRef?: string }>();
  const plan = useTierMutation(({ tenantId, ...body }: { tenantId: UUID } & Parameters<typeof tierApi.plan>[1]) => tierApi.plan(tenantId, body));
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await plan.mutateAsync({
        tenantId: v.tenantId,
        toCluster: v.toCluster,
        plannedStart: vnLocalToInstant(v.plannedStart),
        rehearsal: !!v.rehearsal,
        maxDowntimeMinutes: v.maxDowntimeMinutes ?? null,
        reason: v.reason.trim(),
        runbookRef: v.runbookRef?.trim() || null,
      });
      feedback.done(t('tiers.planned'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('tiers.plan')} onCancel={onClose} onOk={() => void submit()} okButtonProps={{ loading: plan.isPending }} okText={t('tiers.plan')} width={560}>
      <Typography.Paragraph type="secondary">{t('tiers.planHint')}</Typography.Paragraph>
      <ConsoleProblem error={plan.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical" name="plan-move" initialValues={{ rehearsal: true, maxDowntimeMinutes: 240 }}>
        <Form.Item name="tenantId" label={t('tiers.tenant')} rules={[{ required: true }]}>
          <TenantPicker aria-label={t('tiers.tenant')} />
        </Form.Item>
        <Form.Item name="toCluster" label={t('tiers.toCluster')} rules={[{ required: true }]}>
          <Select
            aria-label={t('tiers.toCluster')}
            options={clusters.filter((c) => c.status === 'ACTIVE').map((c) => ({ value: c.id, label: `${c.id} (${t(`tiers.kindValue.${c.kind}`)})` }))}
          />
        </Form.Item>
        <Form.Item name="plannedStart" label={t('tiers.plannedStartVn')} rules={[{ required: true }]}>
          <Input type="datetime-local" />
        </Form.Item>
        <Form.Item name="rehearsal" valuePropName="checked">
          <Checkbox>{t('tiers.rehearsalCheck')}</Checkbox>
        </Form.Item>
        <Form.Item name="maxDowntimeMinutes" label={t('tiers.maxDowntime')}>
          <InputNumber min={1} max={240} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="reason" label={t('tiers.reason')} rules={[{ required: true, whitespace: true }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item name="runbookRef" label={t('tiers.runbookRef')}>
          <Input />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function VerifyModal({ move, onClose }: { move: TierMove; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const [form] = Form.useForm<{ copyStartedAt: string; copyFinishedAt: string; source: string; target: string }>();
  const verify = useTierMutation(({ id, ...body }: { id: UUID } & Parameters<typeof tierApi.verify>[1]) => tierApi.verify(id, body));
  const countsRule = { validator: (_: unknown, v?: string) => (v && parseCounts(v) ? Promise.resolve() : Promise.reject(new Error(t('tiers.countsRule')))) };
  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await verify.mutateAsync({
        id: move.id,
        copyStartedAt: vnLocalToInstant(v.copyStartedAt),
        copyFinishedAt: vnLocalToInstant(v.copyFinishedAt),
        sourceCounts: parseCounts(v.source) ?? {},
        targetCounts: parseCounts(v.target) ?? {},
      });
      feedback.done(t('tiers.verified'));
      onClose();
    } catch {
      // the differing tables are listed by the problem
    }
  };
  return (
    <Modal open title={t('tiers.verifyTitle', { to: move.toCluster })} onCancel={onClose} onOk={() => void submit()} okButtonProps={{ loading: verify.isPending }} okText={t('tiers.verify')} width={640}>
      <Typography.Paragraph type="secondary">{t('tiers.verifyHint')}</Typography.Paragraph>
      <ConsoleProblem error={verify.error} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical" name="verify-move">
        <Space wrap>
          <Form.Item name="copyStartedAt" label={t('tiers.copyStartedAt')} rules={[{ required: true }]}>
            <Input type="datetime-local" />
          </Form.Item>
          <Form.Item name="copyFinishedAt" label={t('tiers.copyFinishedAt')} rules={[{ required: true }]}>
            <Input type="datetime-local" />
          </Form.Item>
        </Space>
        <Form.Item name="source" label={t('tiers.sourceCounts')} rules={[countsRule]}>
          <Input.TextArea rows={4} placeholder={'hr.person,120\ncore.org_unit,5'} />
        </Form.Item>
        <Form.Item name="target" label={t('tiers.targetCounts')} rules={[countsRule]}>
          <Input.TextArea rows={4} placeholder={'hr.person,120\ncore.org_unit,5'} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function SwitchModal({ move, onClose }: { move: TierMove; onClose: () => void }) {
  const { t } = useTranslation(CONSOLE_NS);
  const feedback = useConsoleFeedback();
  const [identityStep, setIdentityStep] = useState('');
  const switchOver = useTierMutation(({ id, step }: { id: UUID; step: string | null }) => tierApi.switchOver(id, step));
  const tierChanges = move.fromTier !== move.toTier;
  const submit = async () => {
    try {
      await switchOver.mutateAsync({ id: move.id, step: identityStep.trim() || null });
      feedback.done(t('tiers.switched'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={t('tiers.switchTitle', { to: move.toCluster })}
      onCancel={onClose}
      onOk={() => void submit()}
      okButtonProps={{ loading: switchOver.isPending, disabled: !move.rehearsal && tierChanges && !identityStep.trim() }}
      okText={t('tiers.switch')}
    >
      <ConsoleProblem error={switchOver.error} style={{ marginBottom: 12 }} />
      <Typography.Paragraph>{move.rehearsal ? t('tiers.switchRehearsalHint') : t('tiers.switchHint')}</Typography.Paragraph>
      {!move.rehearsal && tierChanges ? (
        <Input.TextArea rows={3} aria-label={t('tiers.identityStep')} placeholder={t('tiers.identityStep')} value={identityStep} onChange={(e) => setIdentityStep(e.target.value)} />
      ) : null}
    </Modal>
  );
}
