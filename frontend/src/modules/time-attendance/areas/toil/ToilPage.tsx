import { useState } from 'react';
import { Alert, Button, Card, DatePicker, Empty, Form, Input, InputNumber, Modal, Space, Statistic, Tag, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { EmployeeSelect } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import type { ToilLot, ToilTxn } from './api';
import { useToilAdjust, useToilBalance, useToilExpiry, useToilLedger, useToilSettle } from './queries';
import { TOIL_NS as NS } from './i18n';

/** Minutes as hours with up to 2 decimals. */
export const hours = (minutes: number) => Math.round((minutes / 60) * 100) / 100;

/**
 * `/attendance/toil?employmentId=…`: the TOIL balance of an employee (lots, expiry), its ledger, manual adjustment and
 * settlement, and the tenant's expiry run (BR-ATT-050).
 */
export function ToilPage({ employmentId, onEmploymentChange }: { employmentId?: UUID; onEmploymentChange: (id?: UUID) => void }) {
  const { t } = useTranslation(NS);
  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          <PermissionGate anyOf={P.TOIL_MANAGE}>
            <ExpiryButton />
          </PermissionGate>
        }
      >
        <EmployeeSelect
          aria-label={t('employee')}
          style={{ minWidth: 320 }}
          value={employmentId}
          onChange={(v) => onEmploymentChange(v ?? undefined)}
        />
      </PageHeader>
      {employmentId ? <Balance employmentId={employmentId} /> : <Empty description={t('selectEmployee')} />}
    </div>
  );
}

function Balance({ employmentId }: { employmentId: UUID }) {
  const { t } = useTranslation(NS);
  const balance = useToilBalance(employmentId);
  const ledger = useToilLedger(employmentId);
  const [adjusting, setAdjusting] = useState(false);
  const [settling, setSettling] = useState(false);
  if (balance.error) return <ProblemAlert error={balance.error} />;
  const b = balance.data;
  return (
    <Space direction="vertical" style={{ width: '100%' }} size={16}>
      <Card
        size="small"
        loading={balance.isLoading}
        extra={
          <PermissionGate anyOf={P.TOIL_MANAGE}>
            <Space>
              <Button onClick={() => setAdjusting(true)}>{t('adjust')}</Button>
              <Button onClick={() => setSettling(true)}>{t('settle')}</Button>
            </Space>
          </PermissionGate>
        }
      >
        {b ? (
          <Space direction="vertical">
            {!b.allowed ? <Alert type="info" showIcon message={t('notAllowed')} /> : null}
            <Statistic title={t('available')} value={t('availableValue', { hours: hours(b.availableMin), days: b.availableDays })} />
            <Typography.Text type="secondary">{t('minutesPerDay', { hours: hours(b.minutesPerDay) })}</Typography.Text>
          </Space>
        ) : null}
      </Card>
      <Card size="small" title={t('lots')}>
        <DataTable<ToilLot>
          rowKey={(r) => `${r.workDate}-${r.category}`}
          data={b?.lots}
          isLoading={balance.isLoading}
          columns={[
            { title: t('field.workDate'), key: 'd', render: (_, r) => formatDate(r.workDate) },
            { title: t('field.category'), dataIndex: 'category', key: 'c' },
            { title: t('field.remaining'), key: 'r', align: 'right', render: (_, r) => hours(r.remainingMin) },
            { title: t('field.otBehind'), key: 'o', align: 'right', render: (_, r) => hours(r.remainingOtMin) },
            { title: t('field.expiresOn'), key: 'e', render: (_, r) => (r.expiresOn ? formatDate(r.expiresOn) : t('never')) },
          ]}
        />
      </Card>
      <Card size="small" title={t('ledger')}>
        <DataTable<ToilTxn>
          data={ledger.data}
          isLoading={ledger.isLoading}
          error={ledger.error}
          columns={[
            { title: t('field.txnDate'), key: 'd', render: (_, r) => formatDate(r.txnDate) },
            { title: t('field.txnType'), key: 't', render: (_, r) => <Tag>{t(`txn.${r.txnType}`)}</Tag> },
            { title: t('field.workDate'), key: 'w', render: (_, r) => formatDate(r.lotWorkDate) },
            { title: t('field.category'), dataIndex: 'category', key: 'c' },
            { title: t('field.quantity'), key: 'q', align: 'right', render: (_, r) => hours(r.quantityMin) },
            { title: t('field.action'), key: 'a', render: (_, r) => (r.action ? t(`action.${r.action}`) : '') },
            { title: t('field.reason'), dataIndex: 'reason', key: 'reason' },
          ]}
        />
      </Card>
      <AdjustModal employmentId={employmentId} open={adjusting} onClose={() => setAdjusting(false)} />
      <SettleModal employmentId={employmentId} open={settling} onClose={() => setSettling(false)} />
    </Space>
  );
}

function AdjustModal({ employmentId, open, onClose }: { employmentId: UUID; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ minutes: number; reason: string }>();
  const adjust = useToilAdjust(employmentId);
  const submit = async () => {
    let v: { minutes: number; reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await adjust.mutateAsync(v);
      fb.saved();
      form.resetFields();
      onClose();
    } catch {
      // shown below
    }
  };
  const required = { required: true, message: t('required') };
  return (
    <Modal open={open} title={t('adjustTitle')} onCancel={onClose} onOk={() => void submit()} confirmLoading={adjust.isPending} destroyOnHidden>
      {adjust.error ? <ProblemAlert error={adjust.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="minutes" label={t('field.minutes')} rules={[required]}>
          <InputNumber style={{ width: '100%' }} step={30} />
        </Form.Item>
        <Form.Item name="reason" label={t('field.reason')} rules={[required]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function SettleModal({ employmentId, open, onClose }: { employmentId: UUID; open: boolean; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const settle = useToilSettle(employmentId);
  const [date, setDate] = useState<Dayjs | null>(dayjs());
  const submit = async () => {
    if (!date) return;
    try {
      await settle.mutateAsync(date.format(ISO_DATE));
      fb.saved();
      onClose();
    } catch {
      // shown below
    }
  };
  return (
    <Modal open={open} title={t('settle')} onCancel={onClose} onOk={() => void submit()} confirmLoading={settle.isPending}>
      {settle.error ? <ProblemAlert error={settle.error} style={{ marginBottom: 12 }} /> : null}
      <Form layout="vertical">
        <Form.Item label={t('field.lastWorkingDay')}>
          <DatePicker format={DATE_FORMAT} value={date} onChange={setDate} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

function ExpiryButton() {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const expiry = useToilExpiry();
  const [open, setOpen] = useState(false);
  const [date, setDate] = useState<Dayjs | null>(dayjs());
  const submit = async () => {
    if (!date) return;
    try {
      const r = await expiry.mutateAsync(date.format(ISO_DATE));
      fb.saved(
        t('expiryDone', {
          lots: r.lots,
          employments: r.employments,
          paid: hours(r.paidOtMinutes),
          forfeited: hours(r.forfeitedMinutes),
        }),
      );
      setOpen(false);
    } catch {
      // shown below
    }
  };
  return (
    <>
      <Button onClick={() => setOpen(true)}>{t('expiry')}</Button>
      <Modal open={open} title={t('expiry')} onCancel={() => setOpen(false)} onOk={() => void submit()} confirmLoading={expiry.isPending}>
        {expiry.error ? <ProblemAlert error={expiry.error} style={{ marginBottom: 12 }} /> : null}
        <Form layout="vertical">
          <Form.Item label={t('field.asOf')}>
            <DatePicker format={DATE_FORMAT} value={date} onChange={setDate} style={{ width: '100%' }} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
