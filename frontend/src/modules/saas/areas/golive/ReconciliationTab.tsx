import { useState } from 'react';
import { Alert, App, Button, Card, Form, Input, Modal, Space, Statistic, Tag, Tooltip, Typography } from 'antd';
import { CommentOutlined, SafetyCertificateOutlined, SnippetsOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate, useMe } from '@/shared/auth';
import { DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import { SaasPermissions as P } from '../../permissions';
import { LINE_STATUSES, type PlanView, type ReportLine, type RunView, type SignRole } from './api';
import { useExplain, useFreeze, useReport, useRuns, useSign } from './queries';
import { AreaStatus, Difference } from './components';
import { BlockersTable } from './BlockersTable';
import { GOLIVE_NS } from './i18n';

const num = (v: number | string | null | undefined) => (v === null || v === undefined ? null : Number(v));

/** A number without a currency: control values may be VND or days. */
function Value({ v }: { v: number | string | null | undefined }) {
  const n = num(v);
  if (n === null || Number.isNaN(n)) return <Typography.Text type="secondary">—</Typography.Text>;
  return <>{new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 2 }).format(n)}</>;
}

/**
 * US-SAAS-065/066: the reconciliation report (Core's control-sheet checks plus the customer's totals, tolerance 0; every
 * difference needs an explanation), frozen into a run that HR/C&B and finance sign as two different people.
 */
export function ReconciliationTab({ plan }: { plan: PlanView }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useReport(plan.id);
  const [explaining, setExplaining] = useState<ReportLine | null>(null);
  const open = plan.status !== 'LOCKED';
  const r = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!r) return <DataTable data={[]} isLoading />;
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        {t('recon.hint')}
      </Typography.Paragraph>
      <Space size="large" wrap>
        <Statistic title={t('recon.lines')} value={r.lines.length} />
        <Statistic title={t('recon.differences')} value={r.differenceCount} />
        <Statistic title={t('recon.unexplained')} value={r.unexplainedCount} valueStyle={{ color: r.unexplainedCount ? '#cf1322' : '#3f8600' }} />
        <Statistic title={t('recon.blockers')} value={r.blockers.length} valueStyle={{ color: r.blockers.length ? '#cf1322' : '#3f8600' }} />
      </Space>
      <Card size="small" title={t('recon.report')} extra={<Typography.Text code>{r.sha256.slice(0, 16)}</Typography.Text>}>
        <DataTable<ReportLine>
          rowKey={(l) => `${l.key}|${l.grainKey}`}
          data={r.lines}
          size="small"
          locale={{ emptyText: t('recon.empty') }}
          columns={[
            {
              title: t('field.source'),
              dataIndex: 'source',
              render: (s: string, l) => (
                <Space direction="vertical" size={0}>
                  <Tag>{t(`lineSource.${s}`, { defaultValue: s })}</Tag>
                  {l.importType ? <Typography.Text type="secondary" style={{ fontSize: 12 }}>{l.importType}</Typography.Text> : null}
                </Space>
              ),
            },
            { title: t('field.metric'), dataIndex: 'checkCode', render: (c: string) => <code>{c}</code> },
            { title: t('field.grain'), dataIndex: 'grainKey', render: (g: string) => (g === 'ALL' ? t('totals.all') : <code>{g}</code>) },
            { title: t('recon.control'), dataIndex: 'controlValue', align: 'right', render: (v) => <Value v={v} /> },
            { title: t('recon.imported'), dataIndex: 'importedValue', align: 'right', render: (v) => <Value v={v} /> },
            { title: t('recon.difference'), dataIndex: 'difference', align: 'right', render: (v) => <Difference value={v} /> },
            {
              title: t('field.status'),
              dataIndex: 'status',
              filters: LINE_STATUSES.map((s) => ({ text: t(`lineStatus.${s}`), value: s })),
              onFilter: (v, l) => l.status === v,
              render: (s: string) => <AreaStatus group="lineStatus" status={s} />,
            },
            { title: t('recon.explanation'), dataIndex: 'explanation', render: (e?: string | null) => e ?? null },
            {
              title: '',
              key: 'actions',
              align: 'right',
              render: (_: unknown, l) =>
                l.status !== 'MATCHED' && open ? (
                  <PermissionGate anyOf={P.GOLIVE_UPDATE}>
                    <Button size="small" icon={<CommentOutlined />} onClick={() => setExplaining(l)}>
                      {l.explanation ? t('recon.editExplanation') : t('recon.explain')}
                    </Button>
                  </PermissionGate>
                ) : null,
            },
          ]}
        />
      </Card>
      {r.blockers.length > 0 ? (
        <Card size="small" title={t('plan.blockers')}>
          <BlockersTable blockers={r.blockers} />
        </Card>
      ) : null}
      <RunsCard plan={plan} canFreeze={open} />
      {explaining ? <ExplainModal planId={plan.id} line={explaining} onClose={() => setExplaining(null)} /> : null}
    </Space>
  );
}

function ExplainModal({ planId, line, onClose }: { planId: string; line: ReportLine; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<{ explanation: string }>();
  const explain = useExplain(planId);
  const fb = useFeedback();
  const submit = async () => {
    let v: { explanation: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await explain.mutateAsync({ key: line.key, grainKey: line.grainKey, explanation: v.explanation.trim() });
      fb.saved(t('recon.explained'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('recon.explainTitle', { code: line.checkCode })} okText={t('recon.explain')} confirmLoading={explain.isPending} onOk={() => void submit()} onCancel={onClose}>
      {explain.error ? <ProblemAlert error={explain.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ explanation: line.explanation ?? '' }}>
        <Form.Item name="explanation" label={t('recon.explanation')} rules={[{ required: true, whitespace: true, message: t('recon.explanationRequired') }]}>
          <Input.TextArea rows={4} maxLength={2000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function RunsCard({ plan, canFreeze }: { plan: PlanView; canFreeze: boolean }) {
  const { t } = useTranslation(GOLIVE_NS);
  const me = useMe();
  const runs = useRuns(plan.id);
  const freeze = useFreeze(plan.id);
  const sign = useSign(plan.id);
  const fb = useFeedback();
  const { modal } = App.useApp();
  const doFreeze = async () => {
    try {
      const run = await freeze.mutateAsync();
      fb.done(t('recon.frozen', { no: run.runNo }));
    } catch (e) {
      fb.failed(e);
    }
  };
  const doSign = (run: RunView, role: SignRole) =>
    modal.confirm({
      title: t('recon.signTitle', { role: t(`role.${role}`), no: run.runNo }),
      content: t('recon.signHint'),
      okText: t('recon.sign'),
      onOk: async () => {
        try {
          await sign.mutateAsync({ runId: run.id, role });
          fb.done(t('recon.signed'));
        } catch (e) {
          fb.failed(e);
        }
      },
    });
  const signCell = (run: RunView, role: SignRole) => {
    const by = role === 'HR' ? run.hrSignedBy : run.financeSignedBy;
    const at = role === 'HR' ? run.hrSignedAt : run.financeSignedAt;
    if (by) return <Tag color="green">{t('recon.signedAt', { at: formatDateTime(at) })}</Tag>;
    if (run.status !== 'PENDING' || !canFreeze) return null;
    const other = role === 'HR' ? run.financeSignedBy : run.hrSignedBy;
    const dirty = run.unexplainedCount > 0 || run.blockerCount > 0;
    const samePerson = !!other && other === me.user.id;
    const reason = dirty ? t('recon.notClean') : samePerson ? t('recon.secondSigner') : null;
    return (
      <PermissionGate anyOf={P.GOLIVE_SIGNOFF}>
        <Tooltip title={reason}>
          <Button size="small" type="primary" icon={<SafetyCertificateOutlined />} disabled={!!reason} onClick={() => doSign(run, role)}>
            {t('recon.signAs', { role: t(`role.${role}`) })}
          </Button>
        </Tooltip>
      </PermissionGate>
    );
  };
  return (
    <Card
      size="small"
      title={t('recon.runs')}
      extra={
        canFreeze ? (
          <PermissionGate anyOf={P.GOLIVE_UPDATE}>
            <Button icon={<SnippetsOutlined />} loading={freeze.isPending} onClick={() => void doFreeze()}>
              {t('recon.freeze')}
            </Button>
          </PermissionGate>
        ) : null
      }
    >
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('recon.twoPeople')} />
      <DataTable<RunView>
        data={runs.data ?? []}
        isLoading={runs.isLoading}
        error={runs.error}
        size="small"
        locale={{ emptyText: t('recon.noRuns') }}
        columns={[
          { title: t('recon.runNo'), dataIndex: 'runNo', render: (n: number) => `#${n}` },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <AreaStatus group="runStatus" status={s} /> },
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: (d: string) => formatDateTime(d) },
          {
            title: t('recon.counts'),
            key: 'counts',
            render: (_: unknown, r) => t('recon.countsValue', { lines: r.lineCount, diff: r.differenceCount, open: r.unexplainedCount, blockers: r.blockerCount }),
          },
          { title: t('role.HR'), key: 'hr', render: (_: unknown, r) => signCell(r, 'HR') },
          { title: t('role.FINANCE'), key: 'fin', render: (_: unknown, r) => signCell(r, 'FINANCE') },
        ]}
      />
    </Card>
  );
}
