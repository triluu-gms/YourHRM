import { useState } from 'react';
import { Col, DatePicker, Form, Input, InputNumber, Modal, Radio, Row, Select } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT, ISO_DATE } from '@/shared/format';
import { clean, EmployeeSelect, PayComponentSelect } from '../../common';
import { LOAN_TYPES, ORDER_TYPES, type DeductionOrder } from './api';
import { useCreateLoan, useSaveOrder } from './queries';
import { LOANS_NS } from './i18n';

export const monthIso = (d: Dayjs | null | undefined) => (d ? d.startOf('month').format(ISO_DATE) : null);
const MONTH_FORMAT = 'MM/YYYY';

interface LoanValues {
  employmentId: UUID;
  loanType: string;
  loanNo?: string;
  principal: number;
  planBy: 'count' | 'amount';
  installmentCount?: number;
  installmentAmount?: number;
  startMonth: Dayjs;
  componentCode?: string;
  note?: string;
}

/** A new loan or advance (DRAFT); the schedule is made from the number of instalments or their amount. */
export function CreateLoanDrawer({ legalEntityId, onClose, onCreated }: { legalEntityId?: UUID; onClose: () => void; onCreated: (id: UUID) => void }) {
  const { t } = useTranslation(LOANS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<LoanValues>();
  const create = useCreateLoan();
  const planBy = Form.useWatch('planBy', form) ?? 'count';

  const submit = async () => {
    let v: LoanValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const loan = await create.mutateAsync({
        employmentId: v.employmentId,
        loanType: v.loanType,
        loanNo: clean(v.loanNo),
        principal: v.principal,
        installmentCount: v.planBy === 'count' ? v.installmentCount : null,
        installmentAmount: v.planBy === 'amount' ? v.installmentAmount : null,
        startMonth: monthIso(v.startMonth) as string,
        componentCode: v.componentCode ?? null,
        note: clean(v.note),
      });
      fb.created();
      onCreated(loan.id);
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} title={t('create.title')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<LoanValues> form={form} layout="vertical" initialValues={{ loanType: 'SALARY_ADVANCE', planBy: 'count', installmentCount: 1, startMonth: dayjs().startOf('month') }}>
        <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true, message: t('create.employeeRequired') }]}>
          <EmployeeSelect legalEntityId={legalEntityId} />
        </Form.Item>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="loanType" label={t('field.loanType')} rules={[{ required: true }]}>
              <Select options={LOAN_TYPES.map((x) => ({ value: x, label: t(`loanType.${x}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="loanNo" label={t('field.loanNo')} extra={t('create.loanNoHint')}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="principal" label={t('field.principal')} rules={[{ required: true, message: t('create.principalRequired') }]}>
              <MoneyInput min={1} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="startMonth" label={t('field.startMonth')} rules={[{ required: true, message: t('create.startMonthRequired') }]}>
              <DatePicker picker="month" format={MONTH_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item name="planBy" label={t('create.planBy')}>
          <Radio.Group
            options={[
              { value: 'count', label: t('create.byCount') },
              { value: 'amount', label: t('create.byAmount') },
            ]}
          />
        </Form.Item>
        {planBy === 'count' ? (
          <Form.Item name="installmentCount" label={t('field.installmentCount')} rules={[{ required: true, message: t('create.countRequired') }]}>
            <InputNumber<number> min={1} max={120} precision={0} style={{ width: '100%' }} />
          </Form.Item>
        ) : (
          <Form.Item name="installmentAmount" label={t('field.installmentAmount')} rules={[{ required: true, message: t('create.amountRequired') }]}>
            <MoneyInput min={1} style={{ width: '100%' }} />
          </Form.Item>
        )}
        <Form.Item name="componentCode" label={t('field.component')} extra={t('create.componentHint')}>
          <PayComponentSelect valueKind="code" types={['DEDUCTION']} />
        </Form.Item>
        <Form.Item name="note" label={t('field.note')}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

export type LoanDialog = 'pause' | 'resume' | 'repay' | 'writeOff';

interface ActionValues {
  fromMonth?: Dayjs;
  reason?: string;
  amount?: number;
  date?: Dayjs;
  note?: string;
}

/** Pause / resume / early repayment / write-off of a loan; each asks only what its endpoint needs. */
export function LoanActionModal({
  kind,
  onSubmit,
  onClose,
}: {
  kind: LoanDialog;
  onSubmit: (v: { fromMonth?: string; reason?: string; amount?: number; date?: string; note?: string | null }) => Promise<unknown>;
  onClose: () => void;
}) {
  const { t } = useTranslation(LOANS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ActionValues>();
  const [error, setError] = useState<unknown>(null);
  const [busy, setBusy] = useState(false);

  const ok = async () => {
    let v: ActionValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    setBusy(true);
    try {
      await onSubmit({
        fromMonth: monthIso(v.fromMonth) ?? undefined,
        reason: v.reason?.trim(),
        amount: v.amount,
        date: v.date ? v.date.format(ISO_DATE) : undefined,
        note: clean(v.note),
      });
      fb.done(t(`action.${kind}Done`));
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal
      open
      title={t(`action.${kind}`)}
      okText={t(`action.${kind}`)}
      okButtonProps={{ danger: kind === 'writeOff', loading: busy }}
      onOk={() => void ok()}
      onCancel={onClose}
    >
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      {kind === 'writeOff' ? <p>{t('action.writeOffHint')}</p> : null}
      <Form<ActionValues> form={form} layout="vertical" initialValues={{ fromMonth: dayjs().startOf('month'), date: dayjs() }}>
        {kind === 'pause' || kind === 'resume' ? (
          <Form.Item name="fromMonth" label={kind === 'pause' ? t('field.pauseFrom') : t('field.resumeFrom')} rules={[{ required: true, message: t('action.monthRequired') }]}>
            <DatePicker picker="month" format={MONTH_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        {kind === 'pause' || kind === 'writeOff' ? (
          <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true, message: t('action.reasonRequired') }]}>
            <Input.TextArea rows={3} />
          </Form.Item>
        ) : null}
        {kind === 'repay' ? (
          <>
            <Form.Item name="amount" label={t('field.amount')} rules={[{ required: true, message: t('action.amountRequired') }]}>
              <MoneyInput min={1} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="date" label={t('field.date')} rules={[{ required: true }]}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
            <Form.Item name="note" label={t('field.note')}>
              <Input />
            </Form.Item>
          </>
        ) : null}
      </Form>
    </Modal>
  );
}

interface OrderValues {
  employmentId: UUID;
  orderType: string;
  componentCode: string;
  amountType: 'FIXED' | 'PERCENT';
  amount?: number;
  pct?: number;
  capPct?: number;
  totalAmount?: number;
  priority?: number;
  fromMonth: Dayjs;
  toMonth?: Dayjs | null;
  referenceNo?: string;
  note?: string;
}

/** Creates a deduction order, or changes the terms of an open one (employee, type, component and start stay). */
export function OrderDrawer({ order, legalEntityId, onClose }: { order?: DeductionOrder; legalEntityId?: UUID; onClose: () => void }) {
  const { t } = useTranslation(LOANS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<OrderValues>();
  const save = useSaveOrder();
  const amountType = Form.useWatch('amountType', form) ?? order?.amountType ?? 'FIXED';

  const submit = async () => {
    let v: OrderValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        id: order?.id,
        body: {
          employmentId: order ? null : v.employmentId,
          orderType: order ? null : v.orderType,
          componentCode: order ? null : v.componentCode,
          amountType: v.amountType,
          amount: v.amountType === 'FIXED' ? v.amount : null,
          pct: v.amountType === 'PERCENT' ? v.pct : null,
          capPct: v.capPct ?? null,
          totalAmount: v.totalAmount ?? null,
          priority: v.priority ?? null,
          fromMonth: order ? null : monthIso(v.fromMonth),
          toMonth: monthIso(v.toMonth),
          sourceType: order ? null : 'MANUAL',
          referenceNo: clean(v.referenceNo),
          note: clean(v.note),
          version: order?.version ?? null,
        },
      });
      if (order) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer
      open
      width={640}
      onClose={onClose}
      title={order ? t('order.editTitle', { code: order.componentCode }) : t('order.createTitle')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<OrderValues>
        form={form}
        layout="vertical"
        initialValues={
          order
            ? {
                employmentId: order.employmentId,
                orderType: order.orderType,
                componentCode: order.componentCode,
                amountType: order.amountType,
                amount: order.amount ?? undefined,
                pct: order.pct ?? undefined,
                capPct: order.capPct ?? undefined,
                totalAmount: order.totalAmount ?? undefined,
                priority: order.priority,
                fromMonth: dayjs(order.fromMonth),
                toMonth: order.toMonth ? dayjs(order.toMonth) : null,
                referenceNo: order.referenceNo ?? undefined,
                note: order.note ?? undefined,
              }
            : { orderType: 'COURT_ORDER', amountType: 'FIXED', priority: 1, fromMonth: dayjs().startOf('month') }
        }
      >
        {order ? null : (
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true, message: t('create.employeeRequired') }]}>
            <EmployeeSelect legalEntityId={legalEntityId} />
          </Form.Item>
        )}
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="orderType" label={t('field.orderType')} rules={[{ required: true }]}>
              <Select disabled={!!order} options={ORDER_TYPES.map((x) => ({ value: x, label: t(`orderType.${x}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="componentCode" label={t('field.component')} rules={[{ required: true, message: t('order.componentRequired') }]}>
              <PayComponentSelect valueKind="code" types={['DEDUCTION']} disabled={!!order} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item name="amountType" label={t('field.amountType')}>
          <Radio.Group options={(['FIXED', 'PERCENT'] as const).map((x) => ({ value: x, label: t(`amountType.${x}`) }))} />
        </Form.Item>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            {amountType === 'FIXED' ? (
              <Form.Item name="amount" label={t('field.monthlyAmount')} rules={[{ required: true, message: t('action.amountRequired') }]}>
                <MoneyInput min={1} style={{ width: '100%' }} />
              </Form.Item>
            ) : (
              <Form.Item name="pct" label={t('field.pct')} rules={[{ required: true, message: t('order.pctRequired') }]}>
                <InputNumber<number> min={0.01} max={100} addonAfter="%" style={{ width: '100%' }} />
              </Form.Item>
            )}
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="capPct" label={t('field.capPct')} extra={t('order.capHint')}>
              <InputNumber<number> min={0.01} max={100} addonAfter="%" style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="totalAmount" label={t('field.totalAmount')} extra={t('order.totalHint')}>
              <MoneyInput min={1} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="priority" label={t('field.priority')} extra={t('order.priorityHint')}>
              <InputNumber<number> min={1} max={99} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={12}>
            <Form.Item name="fromMonth" label={t('field.fromMonth')} rules={[{ required: true, message: t('action.monthRequired') }]}>
              <DatePicker picker="month" format={MONTH_FORMAT} disabled={!!order} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={12}>
            <Form.Item name="toMonth" label={t('field.toMonth')}>
              <DatePicker picker="month" format={MONTH_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item name="referenceNo" label={t('field.referenceNo')}>
          <Input />
        </Form.Item>
        <Form.Item name="note" label={t('field.note')}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
