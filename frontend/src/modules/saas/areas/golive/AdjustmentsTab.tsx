import { useState } from 'react';
import { Alert, Button, DatePicker, Drawer, Form, Input, InputNumber, Modal, Radio, Select, Space, Tooltip, Typography } from 'antd';
import { CheckOutlined, EyeOutlined, MinusCircleOutlined, PlusOutlined, SendOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { Dayjs } from 'dayjs';
import { PermissionGate, useMe } from '@/shared/auth';
import { ConfirmButton, DataTable, DescriptionList, FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime } from '@/shared/format';
import type { UUID } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { ADJUSTMENT_LEDGERS, monthLabel, type AdjustmentLine, type BatchView, type PlanView } from './api';
import { useAdjustment, useAdjustments, useCreateAdjustment, useDecideAdjustment, useSubmitAdjustment } from './queries';
import { Amount, AreaStatus } from './components';
import { GOLIVE_NS } from './i18n';

/**
 * US-SAAS-068: once the plan is locked, opening balances change only through an audited adjustment batch with a
 * reason and lines. The requester submits it; someone else approves or rejects it (four eyes).
 */
export function AdjustmentsTab({ plan }: { plan: PlanView }) {
  const { t } = useTranslation(GOLIVE_NS);
  const me = useMe();
  const q = useAdjustments(plan.id);
  const submit = useSubmitAdjustment(plan.id);
  const fb = useFeedback();
  const [creating, setCreating] = useState(false);
  const [viewing, setViewing] = useState<UUID | null>(null);
  const [deciding, setDeciding] = useState<BatchView | null>(null);
  const locked = plan.status === 'LOCKED';
  const doSubmit = async (b: BatchView) => {
    try {
      await submit.mutateAsync(b.id);
      fb.done(t('adj.submitted'));
    } catch (e) {
      fb.failed(e);
    }
  };
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        {t('adj.hint')}
      </Typography.Paragraph>
      {!locked ? <Alert type="info" showIcon message={t('adj.notLocked')} /> : null}
      <PermissionGate anyOf={P.GOLIVE_UPDATE}>
        <Button type="primary" icon={<PlusOutlined />} disabled={!locked} onClick={() => setCreating(true)}>
          {t('adj.create')}
        </Button>
      </PermissionGate>
      <DataTable<BatchView>
        data={q.data ?? []}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        locale={{ emptyText: t('adj.empty') }}
        columns={[
          { title: t('adj.batchNo'), dataIndex: 'batchNo' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <AreaStatus group="batchStatus" status={s} /> },
          { title: t('adj.reason'), dataIndex: 'reason', ellipsis: true },
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: (d: string) => formatDateTime(d) },
          { title: t('adj.decidedAt'), dataIndex: 'decidedAt', render: (d?: string | null) => formatDateTime(d) },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_: unknown, b) => {
              const own = !!b.requestedBy && b.requestedBy === me.user.id;
              return (
                <Space size={4}>
                  <Button size="small" icon={<EyeOutlined />} onClick={() => setViewing(b.id)}>
                    {t('adj.view')}
                  </Button>
                  {b.status === 'DRAFT' ? (
                    <PermissionGate anyOf={P.GOLIVE_UPDATE}>
                      <ConfirmButton size="small" icon={<SendOutlined />} title={t('adj.submitConfirm')} onConfirm={() => doSubmit(b)}>
                        {t('adj.submit')}
                      </ConfirmButton>
                    </PermissionGate>
                  ) : null}
                  {b.status === 'SUBMITTED' ? (
                    <PermissionGate anyOf={P.GOLIVE_ADJUSTMENT_APPROVE}>
                      <Tooltip title={own ? t('adj.fourEyes') : null}>
                        <Button size="small" type="primary" icon={<CheckOutlined />} disabled={own} onClick={() => setDeciding(b)}>
                          {t('adj.decide')}
                        </Button>
                      </Tooltip>
                    </PermissionGate>
                  ) : null}
                </Space>
              );
            },
          },
        ]}
      />
      {creating ? <CreateBatchDrawer plan={plan} onClose={() => setCreating(false)} /> : null}
      {viewing ? <BatchDrawer planId={plan.id} batchId={viewing} onClose={() => setViewing(null)} /> : null}
      {deciding ? <DecideModal planId={plan.id} batch={deciding} onClose={() => setDeciding(null)} /> : null}
    </Space>
  );
}

function LinesTable({ lines }: { lines: AdjustmentLine[] }) {
  const { t } = useTranslation(GOLIVE_NS);
  return (
    <DataTable<AdjustmentLine>
      rowKey="lineNo"
      data={lines}
      size="small"
      columns={[
        { title: '#', dataIndex: 'lineNo', width: 48 },
        { title: t('adj.ledger'), dataIndex: 'ledger', render: (l: string) => t(`ledger.${l}`, { defaultValue: l }) },
        { title: t('field.employeeNo'), dataIndex: 'employeeNo' },
        { title: t('field.month'), dataIndex: 'month', render: (m: string) => monthLabel(m) },
        { title: t('field.code'), dataIndex: 'code', render: (c: string) => <code>{c}</code> },
        { title: t('adj.delta'), dataIndex: 'delta', align: 'right', render: (v: number | string) => <Amount value={v} /> },
        { title: t('field.note'), dataIndex: 'note' },
      ]}
    />
  );
}

function BatchDrawer({ planId, batchId, onClose }: { planId: UUID; batchId: UUID; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useAdjustment(planId, batchId);
  const b = q.data;
  return (
    <Drawer open width={760} title={b ? t('adj.batchTitle', { no: b.batchNo }) : ''} onClose={onClose}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {b ? (
        <Space direction="vertical" size="middle" style={{ width: '100%' }}>
          <DescriptionList
            column={1}
            size="small"
            items={[
              { label: t('field.status'), value: <AreaStatus group="batchStatus" status={b.status} /> },
              { label: t('adj.reason'), value: b.reason },
              { label: t('field.createdAt'), value: formatDateTime(b.createdAt) },
              { label: t('adj.submittedAt'), value: formatDateTime(b.submittedAt), hideEmpty: true },
              { label: t('adj.decidedAt'), value: formatDateTime(b.decidedAt), hideEmpty: true },
              { label: t('adj.decisionNote'), value: b.decisionNote, hideEmpty: true },
              { label: t('adj.applied'), value: b.appliedLedgers?.length ? `${b.appliedLedgers.join(', ')} · ${formatDateTime(b.appliedAt)}` : null, hideEmpty: true },
            ]}
          />
          <LinesTable lines={b.lines} />
        </Space>
      ) : (
        <DataTable data={[]} isLoading />
      )}
    </Drawer>
  );
}

interface LineForm {
  ledger: string;
  employeeNo: string;
  month: Dayjs;
  code: string;
  delta: number;
  note?: string;
}

function CreateBatchDrawer({ plan, onClose }: { plan: PlanView; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<{ reason: string; lines: LineForm[] }>();
  const create = useCreateAdjustment(plan.id);
  const fb = useFeedback();
  const submit = async () => {
    let v: { reason: string; lines: LineForm[] };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        reason: v.reason.trim(),
        lines: (v.lines ?? []).map((l) => ({
          ledger: l.ledger,
          employeeNo: l.employeeNo.trim(),
          month: l.month.startOf('month').format('YYYY-MM-DD'),
          code: l.code.trim().toUpperCase(),
          delta: l.delta,
          note: l.note?.trim() || null,
        })),
      });
      fb.created();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open width={880} title={t('adj.create')} onClose={onClose} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Typography.Paragraph type="secondary">{t('adj.createHint', { from: monthLabel(plan.taxYearStart), to: monthLabel(plan.goLiveMonth) })}</Typography.Paragraph>
      <Form form={form} layout="vertical" initialValues={{ lines: [{ ledger: 'YTD' }] }}>
        <Form.Item name="reason" label={t('adj.reason')} rules={[{ required: true, whitespace: true, message: t('adj.reasonRequired') }]}>
          <Input.TextArea rows={2} maxLength={2000} />
        </Form.Item>
        <Form.List name="lines" rules={[{ validator: async (_, lines) => (lines?.length ? undefined : Promise.reject(new Error(t('adj.linesRequired')))) }]}>
          {(fields, { add, remove }, { errors }) => (
            <>
              {fields.map((f, i) => (
                <Space key={f.key} align="start" wrap style={{ display: 'flex', marginBottom: 4 }}>
                  <Form.Item name={[f.name, 'ledger']} rules={[{ required: true }]} style={{ width: 90 }}>
                    <Select aria-label={t('adj.ledger')} options={ADJUSTMENT_LEDGERS.map((l) => ({ value: l, label: t(`ledger.${l}`) }))} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'employeeNo']} rules={[{ required: true, whitespace: true, message: t('adj.employeeRequired') }]}>
                    <Input aria-label={`${t('field.employeeNo')} ${i + 1}`} placeholder={t('field.employeeNo')} style={{ width: 120 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'month']} rules={[{ required: true, message: t('adj.monthRequired') }]}>
                    <DatePicker aria-label={`${t('field.month')} ${i + 1}`} picker="month" format="MM/YYYY" placeholder={t('field.month')} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'code']} normalize={(v: string) => v?.toUpperCase()} rules={[{ required: true, pattern: /^[A-Z][A-Z0-9_]{1,39}$/, message: t('totals.metricInvalid') }]}>
                    <Input aria-label={`${t('field.code')} ${i + 1}`} placeholder={t('field.code')} style={{ width: 140 }} />
                  </Form.Item>
                  <Form.Item
                    name={[f.name, 'delta']}
                    rules={[{ validator: async (_, v) => (typeof v === 'number' && v !== 0 ? undefined : Promise.reject(new Error(t('adj.deltaRequired')))) }]}
                  >
                    <InputNumber<number> aria-label={`${t('adj.delta')} ${i + 1}`} placeholder={t('adj.delta')} style={{ width: 150 }} />
                  </Form.Item>
                  <Form.Item name={[f.name, 'note']}>
                    <Input aria-label={`${t('field.note')} ${i + 1}`} placeholder={t('field.note')} style={{ width: 160 }} />
                  </Form.Item>
                  {fields.length > 1 ? <MinusCircleOutlined aria-label={t('adj.removeLine')} style={{ marginTop: 8 }} onClick={() => remove(f.name)} /> : null}
                </Space>
              ))}
              <Form.ErrorList errors={errors} />
              <Button type="dashed" icon={<PlusOutlined />} onClick={() => add({ ledger: 'YTD' })}>
                {t('adj.addLine')}
              </Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

function DecideModal({ planId, batch, onClose }: { planId: UUID; batch: BatchView; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<{ approve: boolean; note?: string }>();
  const decide = useDecideAdjustment(planId);
  const detail = useAdjustment(planId, batch.id);
  const fb = useFeedback();
  const approve = Form.useWatch('approve', form);
  const submit = async () => {
    let v: { approve: boolean; note?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await decide.mutateAsync({ batchId: batch.id, approve: v.approve, note: v.note?.trim() || null });
      fb.done(v.approve ? t('adj.approved') : t('adj.rejected'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open width={760} title={t('adj.decideTitle', { no: batch.batchNo })} okText={t('adj.decide')} confirmLoading={decide.isPending} onOk={() => void submit()} onCancel={onClose}>
      {decide.error ? <ProblemAlert error={decide.error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph>
        <strong>{t('adj.reason')}:</strong> {batch.reason}
      </Typography.Paragraph>
      <LinesTable lines={detail.data?.lines ?? batch.lines} />
      <Form form={form} layout="vertical" initialValues={{ approve: true }} style={{ marginTop: 12 }}>
        <Form.Item name="approve">
          <Radio.Group
            options={[
              { value: true, label: t('adj.approve') },
              { value: false, label: t('adj.reject') },
            ]}
          />
        </Form.Item>
        <Form.Item name="note" label={t('field.note')} rules={approve === false ? [{ required: true, whitespace: true, message: t('adj.noteRequired') }] : []}>
          <Input.TextArea rows={2} maxLength={2000} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
