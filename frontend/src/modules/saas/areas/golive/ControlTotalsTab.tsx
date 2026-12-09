import { useState } from 'react';
import { Alert, Button, Form, Input, InputNumber, Modal, Select, Space, Tag, Typography, Upload } from 'antd';
import { DeleteOutlined, DownloadOutlined, EditOutlined, PlusOutlined, UploadOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDateTime, formatNumber } from '@/shared/format';
import { saveBlob } from '@/shared/api';
import { SaasPermissions as P } from '../../permissions';
import { CONTROL_SOURCES, type ControlTotal, type ControlTotalRequest, type PlanView } from './api';
import { useControlTotals, usePutControlTotals } from './queries';
import { GOLIVE_NS } from './i18n';

const METRIC = /^[A-Z][A-Z0-9_]{1,39}$/;
const CSV_HEADER = 'source,metric,grain_key,value';

/**
 * Parses the control-totals CSV (`source,metric,grain_key,value`, header optional, `,` or `;`); returns the requests or
 * the 1-based line numbers that are wrong.
 */
export function parseTotalsCsv(text: string): { totals: ControlTotalRequest[]; badLines: number[] } {
  const totals: ControlTotalRequest[] = [];
  const badLines: number[] = [];
  text
    .replace(/^\uFEFF/, '')
    .split(/\r?\n/)
    .forEach((raw, i) => {
      const line = raw.trim();
      if (!line || (i === 0 && /^source[,;]/i.test(line))) return;
      const cells = line.split(/[,;]/).map((c) => c.trim().replace(/^"(.*)"$/, '$1'));
      const [source, metric, grain, value] = cells;
      const m = (metric ?? '').toUpperCase();
      const s = (source || 'OTHER').toUpperCase();
      const v = Number((value ?? '').replace(/\s/g, ''));
      if (!METRIC.test(m) || !(CONTROL_SOURCES as readonly string[]).includes(s) || value === undefined || value === '' || Number.isNaN(v)) {
        badLines.push(i + 1);
        return;
      }
      totals.push({ source: s, metric: m, grainKey: grain || 'ALL', value: v });
    });
  return { totals, badLines };
}

/**
 * US-SAAS-064: the customer's own control totals (last legacy payroll, VSS C12, PIT 05/KK, leave report, loan register)
 * per metric (a check code) and grain (ALL, a month, an employee no). They are compared with the imported values in the
 * reconciliation. Entered one by one or uploaded as a CSV.
 */
export function ControlTotalsTab({ plan }: { plan: PlanView }) {
  const { t } = useTranslation(GOLIVE_NS);
  const q = useControlTotals(plan.id);
  const put = usePutControlTotals(plan.id);
  const fb = useFeedback();
  const [editing, setEditing] = useState<ControlTotal | 'new' | null>(null);
  const [upload, setUpload] = useState<{ totals: ControlTotalRequest[]; badLines: number[] } | null>(null);
  const open = plan.status !== 'LOCKED';
  const remove = async (x: ControlTotal) => {
    try {
      await put.mutateAsync([{ metric: x.metric, grainKey: x.grainKey, value: null }]);
      fb.deleted();
    } catch (e) {
      fb.failed(e);
    }
  };
  const template = () => saveBlob(new Blob([`\uFEFF${CSV_HEADER}\nLEGACY_PAYROLL,GROSS_TOTAL,ALL,0\n`], { type: 'text/csv' }), 'control-totals.csv');
  return (
    <Space direction="vertical" size="middle" style={{ width: '100%' }}>
      <Typography.Paragraph type="secondary" style={{ marginBottom: 0 }}>
        {t('totals.hint')}
      </Typography.Paragraph>
      {!open ? <Alert type="info" showIcon message={t('totals.locked')} /> : null}
      <Space wrap>
        <PermissionGate anyOf={P.GOLIVE_UPDATE}>
          <Button type="primary" icon={<PlusOutlined />} disabled={!open} onClick={() => setEditing('new')}>
            {t('totals.add')}
          </Button>
          <Upload
            accept=".csv,text/csv"
            showUploadList={false}
            disabled={!open}
            beforeUpload={(file) => {
              void file.text().then((text) => setUpload(parseTotalsCsv(text)));
              return false;
            }}
          >
            <Button icon={<UploadOutlined />} disabled={!open}>
              {t('totals.upload')}
            </Button>
          </Upload>
        </PermissionGate>
        <Button icon={<DownloadOutlined />} onClick={template}>
          {t('totals.csvTemplate')}
        </Button>
      </Space>
      <DataTable<ControlTotal>
        data={q.data ?? []}
        isLoading={q.isLoading}
        error={q.error}
        size="small"
        locale={{ emptyText: t('totals.empty') }}
        columns={[
          { title: t('field.source'), dataIndex: 'source', render: (s: string) => <Tag>{t(`source.${s}`, { defaultValue: s })}</Tag> },
          { title: t('field.metric'), dataIndex: 'metric', render: (m: string) => <code>{m}</code> },
          { title: t('field.grain'), dataIndex: 'grainKey', render: (g: string) => (g === 'ALL' ? t('totals.all') : <code>{g}</code>) },
          { title: t('field.value'), dataIndex: 'value', align: 'right', render: (v: number | string) => formatNumber(Number(v)) },
          { title: t('field.enteredAt'), dataIndex: 'enteredAt', render: (d?: string | null) => formatDateTime(d) },
          {
            title: '',
            key: 'actions',
            align: 'right',
            render: (_: unknown, x) =>
              open ? (
                <PermissionGate anyOf={P.GOLIVE_UPDATE}>
                  <Space size={4}>
                    <Button size="small" icon={<EditOutlined />} aria-label={t('totals.edit')} onClick={() => setEditing(x)} />
                    <ConfirmButton size="small" danger icon={<DeleteOutlined />} aria-label={t('totals.delete')} title={t('totals.deleteConfirm')} onConfirm={() => remove(x)} />
                  </Space>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      {editing ? <TotalDrawer planId={plan.id} total={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
      {upload ? <UploadModal planId={plan.id} parsed={upload} onClose={() => setUpload(null)} /> : null}
    </Space>
  );
}

interface TotalForm {
  source: string;
  metric: string;
  grainKey?: string;
  value: number;
}

function TotalDrawer({ planId, total, onClose }: { planId: string; total: ControlTotal | null; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const [form] = Form.useForm<TotalForm>();
  const put = usePutControlTotals(planId);
  const fb = useFeedback();
  const submit = async () => {
    let v: TotalForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await put.mutateAsync([{ source: v.source, metric: v.metric.trim().toUpperCase(), grainKey: v.grainKey?.trim() || 'ALL', value: v.value }]);
      fb.saved();
      onClose();
    } catch {
      // shown in the drawer
    }
  };
  return (
    <FormDrawer open title={total ? t('totals.edit') : t('totals.add')} onClose={onClose} onSubmit={() => void submit()} submitting={put.isPending} error={put.error}>
      <Form<TotalForm>
        form={form}
        layout="vertical"
        initialValues={total ? { source: total.source, metric: total.metric, grainKey: total.grainKey, value: Number(total.value) } : { source: 'LEGACY_PAYROLL', grainKey: 'ALL' }}
      >
        <Form.Item name="source" label={t('field.source')} rules={[{ required: true }]}>
          <Select options={CONTROL_SOURCES.map((s) => ({ value: s, label: t(`source.${s}`) }))} />
        </Form.Item>
        <Form.Item
          name="metric"
          label={t('field.metric')}
          extra={t('totals.metricHint')}
          normalize={(v: string) => v?.toUpperCase()}
          rules={[{ required: true, pattern: METRIC, message: t('totals.metricInvalid') }]}
        >
          <Input disabled={!!total} maxLength={40} />
        </Form.Item>
        <Form.Item name="grainKey" label={t('field.grain')} extra={t('totals.grainHint')}>
          <Input disabled={!!total} maxLength={64} />
        </Form.Item>
        <Form.Item name="value" label={t('field.value')} rules={[{ required: true, message: t('totals.valueRequired') }]}>
          <InputNumber<number> style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function UploadModal({ planId, parsed, onClose }: { planId: string; parsed: { totals: ControlTotalRequest[]; badLines: number[] }; onClose: () => void }) {
  const { t } = useTranslation(GOLIVE_NS);
  const put = usePutControlTotals(planId);
  const fb = useFeedback();
  const ok = parsed.badLines.length === 0 && parsed.totals.length > 0;
  const submit = async () => {
    try {
      await put.mutateAsync(parsed.totals);
      fb.saved(t('totals.uploaded', { count: parsed.totals.length }));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal open title={t('totals.uploadTitle')} okText={t('totals.uploadOk')} okButtonProps={{ disabled: !ok }} confirmLoading={put.isPending} onOk={() => void submit()} onCancel={onClose}>
      {put.error ? <ProblemAlert error={put.error} style={{ marginBottom: 12 }} /> : null}
      {parsed.badLines.length > 0 ? (
        <Alert type="error" showIcon style={{ marginBottom: 12 }} message={t('totals.badLines', { lines: parsed.badLines.join(', ') })} description={t('totals.csvFormat', { header: CSV_HEADER })} />
      ) : null}
      <Typography.Paragraph>{t('totals.uploadSummary', { count: parsed.totals.length })}</Typography.Paragraph>
      <DataTable<ControlTotalRequest & { i: number }>
        rowKey="i"
        size="small"
        data={parsed.totals.map((x, i) => ({ ...x, i }))}
        columns={[
          { title: t('field.source'), dataIndex: 'source' },
          { title: t('field.metric'), dataIndex: 'metric' },
          { title: t('field.grain'), dataIndex: 'grainKey' },
          { title: t('field.value'), dataIndex: 'value', align: 'right', render: (v: number) => formatNumber(v) },
        ]}
      />
    </Modal>
  );
}
