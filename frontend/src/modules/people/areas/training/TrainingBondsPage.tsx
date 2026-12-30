import { useEffect, useState } from 'react';
import { Button, DatePicker, Dropdown, Form, Input, InputNumber, Modal, Select, Tag } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DataTable, FormDrawer, MoneyInput, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { applyFieldErrors, EmployeeSelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { BOND_STATUSES, REFUND_METHODS, type BondView } from './api';
import { useBonds, useCancelBond, useCreateBond, useRequestRefund, useSessions, useSignBond, useWaiveBond } from './queries';
import { TRAINING_NS } from './i18n';

const BOND_COLOR: Record<string, string> = {
  ACTIVE: 'blue',
  REFUND_REVIEW: 'gold',
  REFUND_REQUESTED: 'red',
  WAIVED: 'default',
  COMPLETED: 'green',
  CANCELLED: 'default',
};

type Action = 'sign' | 'cancel' | 'request' | 'waive';

/** The actions a commitment in `status` allows (`TrainingBondService`). */
export function bondActions(status: string): Action[] {
  switch (status) {
    case 'DRAFT':
      return ['sign', 'cancel'];
    case 'ACTIVE':
      return ['cancel'];
    case 'REFUND_REVIEW':
      return ['request', 'waive'];
    case 'REFUND_REQUESTED':
      return ['waive'];
    default:
      return [];
  }
}

/**
 * Training commitments (BR-PPL-101): the cost and commitment period an employee signs for; on early leave the
 * backend computes the refund (pro rata or full) and HR requests or waives it for the final settlement.
 */
export function TrainingBondsPage() {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.TRAINING_BOND_UPDATE);
  const [status, setStatus] = useState<string | undefined>();
  const query = useBonds(status);
  const cancel = useCancelBond();
  const request = useRequestRefund();
  const [creating, setCreating] = useState(false);
  const [dialog, setDialog] = useState<{ bond: BondView; action: 'sign' | 'waive' } | null>(null);

  const act = async (b: BondView, a: Action) => {
    if (a === 'sign' || a === 'waive') {
      setDialog({ bond: b, action: a });
      return;
    }
    try {
      if (a === 'cancel') await cancel.mutateAsync({ id: b.id, version: b.version ?? 0 });
      else await request.mutateAsync({ id: b.id, version: b.version ?? 0 });
      fb.done(tt('bonds.updated'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={tt('bonds.title')}
        subTitle={tt('bonds.intro')}
        extra={
          <>
            <Select
              allowClear
              style={{ width: 220 }}
              placeholder={tt('sessions.status')}
              value={status}
              onChange={setStatus}
              options={BOND_STATUSES.map((s) => ({ value: s, label: tt(`statuses.${s}`) }))}
            />
            {canUpdate && (
              <Button type="primary" onClick={() => setCreating(true)}>
                {tt('bonds.new')}
              </Button>
            )}
          </>
        }
      />
      <DataTable<BondView>
        data={query.data}
        isLoading={query.isLoading}
        error={query.error}
        locale={{ emptyText: tt('bonds.empty') }}
        columns={[
          { title: tt('detail.employee'), key: 'employee', render: (_, b) => `${b.employeeNo ?? ''} – ${b.employeeName ?? ''}` },
          { title: tt('bonds.titleField'), dataIndex: 'title' },
          { title: tt('bonds.cost'), dataIndex: 'trainingCostAmount', align: 'right', render: (v: number, b) => formatMoney(v, b.currencyCode) },
          { title: tt('mine.commitment'), key: 'commitment', render: (_, b) => `${formatDate(b.commitmentStart)} – ${formatDate(b.commitmentEnd)}` },
          { title: tt('bonds.method'), dataIndex: 'refundMethod', render: (v: string) => tt(`refundMethods.${v}`, { defaultValue: v }) },
          { title: tt('mine.refund'), dataIndex: 'refundAmount', align: 'right', render: (v: number | null, b) => (v == null ? '—' : formatMoney(v, b.currencyCode)) },
          { title: tt('sessions.status'), dataIndex: 'status', render: (v: string) => <Tag color={BOND_COLOR[v]}>{tt(`statuses.${v}`, { defaultValue: v })}</Tag> },
          {
            title: t('field.actions'),
            key: 'actions',
            render: (_, b) =>
              canUpdate && bondActions(b.status).length > 0 ? (
                <Dropdown
                  menu={{
                    items: bondActions(b.status).map((a) => ({ key: a, label: tt(`bonds.actions.${a}`), danger: a === 'cancel' })),
                    onClick: ({ key }) => void act(b, key as Action),
                  }}
                >
                  <Button type="link" size="small">
                    {t('action.more')}
                  </Button>
                </Dropdown>
              ) : null,
          },
        ]}
      />
      <CreateBondDrawer open={creating} onClose={() => setCreating(false)} />
      <BondDialog value={dialog} onClose={() => setDialog(null)} />
    </div>
  );
}

function BondDialog({ value, onClose }: { value: { bond: BondView; action: 'sign' | 'waive' } | null; onClose: () => void }) {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const sign = useSignBond();
  const waive = useWaiveBond();
  const [date, setDate] = useState<Dayjs | null>(dayjs());
  const [reason, setReason] = useState('');

  useEffect(() => {
    setDate(dayjs());
    setReason('');
  }, [value]);

  const submit = async () => {
    if (!value) return;
    const { bond, action } = value;
    try {
      if (action === 'sign') await sign.mutateAsync({ id: bond.id, signedDate: toIsoDate(date) as string, version: bond.version ?? 0 });
      else await waive.mutateAsync({ id: bond.id, reason: reason.trim(), version: bond.version ?? 0 });
      fb.done(tt('bonds.updated'));
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };

  const signing = value?.action === 'sign';
  return (
    <Modal
      open={!!value}
      title={value ? tt(`bonds.actions.${value.action}`) : ''}
      onOk={() => void submit()}
      okButtonProps={{ disabled: signing ? !date : !reason.trim() }}
      confirmLoading={sign.isPending || waive.isPending}
      onCancel={onClose}
    >
      {signing ? (
        <DatePicker aria-label={tt('bonds.signedDate')} format={DATE_FORMAT} value={date} onChange={setDate} disabledDate={(d) => d.isAfter(dayjs(), 'day')} />
      ) : (
        <Input.TextArea aria-label={tt('bonds.waiverReason')} placeholder={tt('bonds.waiverReason')} rows={3} value={reason} onChange={(e) => setReason(e.target.value)} />
      )}
    </Modal>
  );
}

interface BondForm {
  employmentId: UUID;
  sessionId?: UUID;
  title: string;
  trainingCostAmount: number;
  commitmentMonths: number;
  commitmentStart: Dayjs;
  refundMethod: string;
}

function CreateBondDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t: tt } = useTranslation(TRAINING_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<BondForm>();
  const create = useCreateBond();
  const sessions = useSessions();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    create.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: BondForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        employmentId: v.employmentId,
        sessionId: v.sessionId ?? null,
        enrolmentId: null,
        title: v.title.trim(),
        trainingCostAmount: v.trainingCostAmount,
        currencyCode: 'VND',
        commitmentMonths: v.commitmentMonths,
        commitmentStart: toIsoDate(v.commitmentStart) as string,
        refundMethod: v.refundMethod,
      });
      fb.done(tt('bonds.created'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: tt('sessions.required') }];
  return (
    <FormDrawer open={open} onClose={onClose} title={tt('bonds.new')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form form={form} layout="vertical" initialValues={{ refundMethod: 'PRO_RATA' }}>
        <Form.Item name="employmentId" label={tt('detail.employee')} rules={required}>
          <EmployeeSelect aria-label={tt('detail.employee')} />
        </Form.Item>
        <Form.Item name="sessionId" label={tt('bonds.session')}>
          <Select
            allowClear
            showSearch
            optionFilterProp="label"
            loading={sessions.isLoading}
            options={(sessions.data ?? []).map((s) => ({ value: s.id, label: `${s.code} – ${s.title}` }))}
            onChange={(id: UUID | undefined) => {
              const s = sessions.data?.find((x) => x.id === id);
              if (!s) return;
              if (!form.getFieldValue('title')) form.setFieldsValue({ title: s.title });
              if (form.getFieldValue('trainingCostAmount') == null && s.costAmount != null) form.setFieldsValue({ trainingCostAmount: s.costAmount });
            }}
          />
        </Form.Item>
        <Form.Item name="title" label={tt('bonds.titleField')} rules={[...required, { max: 300 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="trainingCostAmount" label={tt('bonds.cost')} rules={required}>
          <MoneyInput />
        </Form.Item>
        <Form.Item name="commitmentMonths" label={tt('bonds.months')} rules={required}>
          <InputNumber min={1} precision={0} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="commitmentStart" label={tt('bonds.start')} rules={required}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="refundMethod" label={tt('bonds.method')} rules={required}>
          <Select options={REFUND_METHODS.map((m) => ({ value: m, label: tt(`refundMethods.${m}`) }))} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
