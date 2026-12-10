import { useState } from 'react';
import { Alert, Button, DatePicker, Form, Input, Modal, Space, Tag, Tooltip, Typography } from 'antd';
import { StopOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback, usePaging } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime, ISO_DATE } from '@/shared/format';
import { AttendancePermissions as P } from '../../permissions';
import { MAX_BATCH_RANGE_DAYS, type BatchView } from './api';
import { usePunchImport, usePunchImports, useVoidPunchImport } from './queries';
import { NS } from './components';

const span = (b: BatchView) => (b.firstDate ? `${formatDate(b.firstDate)} – ${formatDate(b.lastDate ?? b.firstDate)}` : '');

/**
 * Punch import batches (ATT-025, US-ATT-020): one row per Core import job of punch files, with the void action. A void
 * keeps the raw punches (BR-ATT-027), excludes them from processing and recalculates their days; a closed period
 * blocks it (the backend answers 409 `period-closed`). `importJobId` (linked from Core's import job page) shows one batch.
 */
export function PunchImportsPage({ importJobId }: { importJobId?: UUID }) {
  const { t } = useTranslation(NS);
  const [range, setRange] = useState<[Dayjs, Dayjs]>(() => [dayjs().subtract(30, 'day'), dayjs()]);
  const [job, setJob] = useState<UUID | undefined>(importJobId);
  const [voiding, setVoiding] = useState<BatchView | null>(null);
  const paging = usePaging(50);
  const canVoid = usePermission(P.PUNCH_VOID);

  const tooLong = range[1].diff(range[0], 'day') > MAX_BATCH_RANGE_DAYS;
  const list = usePunchImports(
    { from: range[0].format(ISO_DATE), to: range[1].format(ISO_DATE), limit: paging.size, offset: paging.page * paging.size },
    !job && !tooLong,
  );
  const one = usePunchImport(job);
  const q = job ? { data: one.data ? [one.data] : undefined, isLoading: one.isLoading, error: one.error } : list;

  return (
    <div>
      <PageHeader title={t('imports.title')} subTitle={t('imports.subtitle')} />

      <Space wrap style={{ marginBottom: 12 }}>
        {job ? (
          <>
            <Typography.Text>
              {t('imports.jobFilter')}: <code>{job}</code>
            </Typography.Text>
            <Button onClick={() => setJob(undefined)}>{t('imports.clearJob')}</Button>
          </>
        ) : (
          <DatePicker.RangePicker
            aria-label={t('field.range')}
            format={DATE_FORMAT}
            allowClear={false}
            value={range}
            onChange={(v) => {
              if (v?.[0] && v[1]) {
                setRange([v[0], v[1]]);
                paging.reset();
              }
            }}
          />
        )}
      </Space>

      {!job && tooLong ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={t('imports.rangeTooLong', { days: MAX_BATCH_RANGE_DAYS })} />
      ) : null}

      <DataTable<BatchView>
        rowKey="importJobId"
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('imports.empty') }}
        paging={job ? undefined : { ...paging, hasMore: (list.data?.length ?? 0) >= paging.size }}
        columns={[
          { title: t('imports.receivedAt'), dataIndex: 'receivedAt', render: (v: string | null) => (v ? formatDateTime(v) : null) },
          { title: t('imports.importJob'), dataIndex: 'importJobId', render: (v: string) => <code title={v}>{v.slice(0, 8)}…</code> },
          { title: t('imports.dates'), key: 'dates', render: (_, b) => span(b) },
          { title: t('imports.punches'), dataIndex: 'punchCount', align: 'right' },
          { title: t('imports.valid'), dataIndex: 'validCount', align: 'right' },
          { title: t('imports.quarantined'), dataIndex: 'quarantinedCount', align: 'right' },
          { title: t('imports.ignored'), dataIndex: 'ignoredCount', align: 'right' },
          { title: t('imports.employees'), dataIndex: 'employmentCount', align: 'right' },
          {
            title: t('imports.state'),
            key: 'state',
            render: (_, b) =>
              b.voided ? (
                <Tooltip title={b.voidReason}>
                  <Tag color="red">{t('imports.voided')}</Tag>
                  {b.voidedAt ? <Typography.Text type="secondary">{t('imports.voidedAt', { at: formatDateTime(b.voidedAt) })}</Typography.Text> : null}
                </Tooltip>
              ) : (
                <Tag color="green">{t('imports.active')}</Tag>
              ),
          },
          ...(canVoid
            ? [
                {
                  key: 'actions',
                  render: (_: unknown, b: BatchView) =>
                    b.voided ? null : (
                      <Button size="small" danger icon={<StopOutlined />} onClick={() => setVoiding(b)}>
                        {t('imports.void')}
                      </Button>
                    ),
                },
              ]
            : []),
        ]}
      />

      {voiding ? <VoidModal batch={voiding} onClose={() => setVoiding(null)} /> : null}
    </div>
  );
}

function VoidModal({ batch, onClose }: { batch: BatchView; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const [reason, setReason] = useState('');
  const voidBatch = useVoidPunchImport();
  const fb = useFeedback();
  const submit = async () => {
    try {
      const r = await voidBatch.mutateAsync({ importJobId: batch.importJobId, reason: reason.trim() });
      fb.done(t('imports.voidDone', { count: r.employmentsRecomputed }));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={t('imports.voidTitle')}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={t('imports.void')}
      cancelText={tc('action.cancel')}
      okButtonProps={{ danger: true, disabled: !reason.trim(), loading: voidBatch.isPending }}
      destroyOnHidden
    >
      {voidBatch.error ? <ProblemAlert error={voidBatch.error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph>
        <code>{batch.importJobId}</code>
        <br />
        {t('imports.voidSummary', {
          punches: batch.punchCount,
          employees: batch.employmentCount,
          from: batch.firstDate ? formatDate(batch.firstDate) : '',
          to: batch.lastDate ? formatDate(batch.lastDate) : '',
        })}
      </Typography.Paragraph>
      <Typography.Paragraph type="secondary">{t('imports.voidHelp')}</Typography.Paragraph>
      <Form layout="vertical">
        <Form.Item label={t('field.reason')} required>
          <Input.TextArea aria-label={t('field.reason')} rows={3} maxLength={500} value={reason} onChange={(e) => setReason(e.target.value)} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
