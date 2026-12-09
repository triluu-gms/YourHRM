import { useState } from 'react';
import { Link } from '@tanstack/react-router';
import { Alert, Button, Empty, Form, Input, Modal, Select, Space, Statistic, Typography } from 'antd';
import { CommentOutlined, DownloadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { DataTable, ProblemAlert, useFeedback } from '@/shared/components';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { goliveApi, monthLabel, type ComparisonRow, type PlanView } from './api';
import { useComparison, useComparisonNote, useComparisonRuns } from './queries';
import { Amount, AreaStatus, Difference } from './components';
import { GOLIVE_NS } from './i18n';

const ROW_STATUSES = ['MATCHED', 'DIFFERENT', 'UNMAPPED'];

/**
 * US-SAAS-069/070: a COMPARISON payroll run against the legacy final payroll loaded as `PAY_LEGACY_PAYROLL`, per
 * employee × element within the plan's tolerance, with notes and a CSV export. Payroll owns the run and the mapping of
 * legacy items to elements (its opening-balance page).
 */
export function ComparisonTab({ plan }: { plan: PlanView }) {
  const { t } = useTranslation(GOLIVE_NS);
  const runs = useComparisonRuns();
  const [runId, setRunId] = useState<UUID | null>(null);
  const mine = (runs.data ?? []).filter((r) => r.legalEntityId === plan.legalEntityId).sort((a, b) => b.periodMonth.localeCompare(a.periodMonth));
  const selected = runId ?? mine[0]?.id ?? null;
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        {t('cmp.hint')}
      </Typography.Paragraph>
      <Space wrap>
        <Select<UUID>
          aria-label={t('cmp.run')}
          placeholder={t('cmp.run')}
          style={{ minWidth: 320 }}
          loading={runs.isLoading}
          value={selected ?? undefined}
          onChange={setRunId}
          options={mine.map((r) => ({ value: r.id, label: `${r.runNo} · ${monthLabel(r.periodMonth)} · ${t(`jobStatus.${r.status}`, { defaultValue: r.status })}` }))}
        />
        <Link to="/core/imports" search={{ type: 'PAY_LEGACY_PAYROLL' }}>
          {t('cmp.loadLegacy')}
        </Link>
        <Link to="/payroll/opening-balances">{t('cmp.mapping')}</Link>
      </Space>
      {runs.error ? <ProblemAlert error={runs.error} /> : null}
      {!runs.isLoading && mine.length === 0 ? (
        <Empty description={t('cmp.noRuns')}>
          <Link to="/payroll/runs">
            <Button>{t('cmp.openRuns')}</Button>
          </Link>
        </Empty>
      ) : null}
      {selected ? <ComparisonReport key={selected} planId={plan.id} runId={selected} /> : null}
    </Space>
  );
}

function ComparisonReport({ planId, runId }: { planId: UUID; runId: UUID }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useComparison(planId, runId);
  const fb = useFeedback();
  const [noting, setNoting] = useState<ComparisonRow | null>(null);
  const v = q.data;
  if (q.error) return <ProblemAlert error={q.error} />;
  if (!v) return <DataTable data={[]} isLoading />;
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Space size="large" wrap align="end">
        <Statistic title={t('cmp.period')} value={v.periodMonth ? `${v.periodMonth.slice(5, 7)}/${v.periodMonth.slice(0, 4)}` : ''} />
        <Statistic title={t('cmp.employees')} value={v.employeeCount} />
        <Statistic title={t('cmp.differences')} value={v.differenceCount} valueStyle={{ color: v.differenceCount ? '#cf1322' : '#3f8600' }} />
        <Statistic title={t('cmp.unmapped')} value={v.unmappedCount} />
        <Statistic title={t('cmp.noted')} value={v.notedCount} />
        <Statistic title={t('field.comparisonTolerance')} value={Number(v.tolerance)} />
        <Button icon={<DownloadOutlined />} onClick={() => goliveApi.exportComparison(planId, runId).catch(fb.failed)}>
          {t('cmp.export')}
        </Button>
      </Space>
      {v.unmappedCount > 0 ? <Alert type="warning" showIcon message={t('cmp.unmappedHint', { count: v.unmappedCount })} /> : null}
      <DataTable<ComparisonRow & { i: number }>
        rowKey="i"
        data={v.rows.map((r, i) => ({ ...r, i }))}
        size="small"
        locale={{ emptyText: t('cmp.empty') }}
        columns={[
          {
            title: t('field.employeeNo'),
            dataIndex: 'employeeNo',
            sorter: (a, b) => a.employeeNo.localeCompare(b.employeeNo),
          },
          { title: t('field.fullName'), dataIndex: 'fullName' },
          { title: t('cmp.element'), dataIndex: 'elementCode', render: (c?: string | null) => (c ? <code>{c}</code> : null) },
          { title: t('cmp.legacyCodes'), dataIndex: 'legacyCodes', render: (c?: string | null) => (c ? <code>{c}</code> : null) },
          { title: t('cmp.legacy'), dataIndex: 'legacyAmount', align: 'right', render: (a) => <Amount value={a} /> },
          { title: t('cmp.yourhrm'), dataIndex: 'yourhrmAmount', align: 'right', render: (a) => <Amount value={a} /> },
          { title: t('recon.difference'), dataIndex: 'difference', align: 'right', render: (a) => <Difference value={a} /> },
          {
            title: t('field.status'),
            dataIndex: 'status',
            filters: ROW_STATUSES.map((s) => ({ text: t(`rowStatus.${s}`), value: s })),
            onFilter: (val, r) => r.status === val,
            render: (s: string) => <AreaStatus group="rowStatus" status={s} />,
          },
          { title: t('field.note'), dataIndex: 'note' },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_: unknown, r) =>
              r.status !== 'MATCHED' && r.elementCode ? (
                <PermissionGate anyOf={P.GOLIVE_UPDATE}>
                  <Button size="small" icon={<CommentOutlined />} aria-label={t('cmp.addNote')} onClick={() => setNoting(r)} />
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {noting ? <NoteModal planId={planId} runId={runId} row={noting} onClose={() => setNoting(null)} /> : null}
    </Space>
  );
}

function NoteModal({ planId, runId, row, onClose }: { planId: UUID; runId: UUID; row: ComparisonRow; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<{ note: string }>();
  const note = useComparisonNote(planId, runId);
  const fb = useFeedback();
  const submit = async () => {
    let v: { note: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await note.mutateAsync({ employeeNo: row.employeeNo, elementCode: row.elementCode as string, note: v.note.trim() });
      fb.saved();
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('cmp.noteTitle', { employee: row.employeeNo, element: row.elementCode })} okText={t('cmp.addNote')} confirmLoading={note.isPending} onOk={() => void submit()} onCancel={onClose}>
      {note.error ? <ProblemAlert error={note.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ note: row.note ?? '' }}>
        <Form.Item name="note" label={t('field.note')} rules={[{ required: true, whitespace: true, message: t('cmp.noteRequired') }]}>
          <Input.TextArea rows={3} maxLength={2000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
