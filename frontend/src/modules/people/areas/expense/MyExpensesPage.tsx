import { useEffect, useState } from 'react';
import { Alert, Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Tag } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, MoneyInput, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { applyFieldErrors, toIsoDate } from '../../common';
import type { AdvanceView, ClaimView } from './api';
import {
  useCreateMyAdvance,
  useCreateMyClaim,
  useMyAdvances,
  useMyClaims,
  useMyTrips,
  useMyTypes,
  useSubmitMyAdvance,
  useSubmitMyClaim,
} from './queries';
import { EXPENSE_NS } from './i18n';

const COLOR: Record<string, string> = { APPROVED: 'green', PAID: 'blue', SETTLED: 'green', REJECTED: 'red', DEDUCTION_REQUESTED: 'orange' };

/** My cash advances and expense claims (ESS, BR-PPL-111/113): request, draft, submit to the line manager. */
export function MyExpensesPage() {
  const { t } = useTranslation();
  const { t: te } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const advances = useMyAdvances();
  const claims = useMyClaims();
  const submitAdvance = useSubmitMyAdvance();
  const submitClaim = useSubmitMyClaim();
  const [newAdvance, setNewAdvance] = useState(false);
  const [newClaim, setNewClaim] = useState(false);

  const run = async (p: Promise<unknown>) => {
    try {
      await p;
      fb.done(te('common.submitted'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={te('mine.title')} />
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Card
          title={te('advances.title')}
          extra={
            <Button type="primary" onClick={() => setNewAdvance(true)}>
              {te('advances.new')}
            </Button>
          }
        >
          <DataTable<AdvanceView>
            data={advances.data}
            isLoading={advances.isLoading}
            error={advances.error}
            locale={{ emptyText: te('advances.empty') }}
            columns={[
              { title: te('advances.no'), dataIndex: 'advanceNo' },
              { title: te('advances.purpose'), dataIndex: 'purpose' },
              { title: te('common.amount'), key: 'amount', align: 'right', render: (_, a) => formatMoney(a.amount, a.currencyCode) },
              { title: te('advances.open'), key: 'open', align: 'right', render: (_, a) => formatMoney(a.openAmount, a.currencyCode) },
              {
                title: te('advances.settleBy'),
                key: 'settleBy',
                render: (_, a) => (
                  <Space>
                    {formatDate(a.settleByDate)}
                    {a.overdue && <Tag color="red">{te('advances.overdue')}</Tag>}
                  </Space>
                ),
              },
              { title: te('common.status'), dataIndex: 'status', render: (v: string) => <Tag color={COLOR[v]}>{te(`statuses.${v}`)}</Tag> },
              {
                title: t('field.actions'),
                key: 'actions',
                render: (_, a) =>
                  a.status === 'DRAFT' ? (
                    <ConfirmButton
                      type="link"
                      size="small"
                      title={te('common.submit')}
                      onConfirm={() => run(submitAdvance.mutateAsync({ id: a.id, version: a.version }))}
                    >
                      {te('common.submit')}
                    </ConfirmButton>
                  ) : null,
              },
            ]}
          />
        </Card>
        <Card
          title={te('claims.title')}
          extra={
            <Button type="primary" onClick={() => setNewClaim(true)}>
              {te('mine.newClaim')}
            </Button>
          }
        >
          <Alert type="info" showIcon message={te('mine.claimsHint')} style={{ marginBottom: 12 }} />
          <DataTable<ClaimView>
            data={claims.data}
            isLoading={claims.isLoading}
            error={claims.error}
            locale={{ emptyText: te('claims.empty') }}
            columns={[
              { title: te('claims.no'), dataIndex: 'claimNo' },
              { title: te('claims.titleField'), dataIndex: 'title' },
              { title: te('claims.total'), key: 'total', align: 'right', render: (_, c) => formatMoney(c.totalAmount, c.currencyCode) },
              { title: te('claims.payable'), key: 'payable', align: 'right', render: (_, c) => formatMoney(c.payableAmount, c.currencyCode) },
              { title: te('common.status'), dataIndex: 'status', render: (v: string) => <Tag color={COLOR[v]}>{te(`statuses.${v}`)}</Tag> },
              {
                title: t('field.actions'),
                key: 'actions',
                render: (_, c) =>
                  c.status === 'DRAFT' ? (
                    <ConfirmButton
                      type="link"
                      size="small"
                      title={te('common.submit')}
                      onConfirm={() => run(submitClaim.mutateAsync({ id: c.id, version: c.version }))}
                    >
                      {te('common.submit')}
                    </ConfirmButton>
                  ) : null,
              },
            ]}
          />
        </Card>
      </Space>
      <AdvanceDrawer open={newAdvance} onClose={() => setNewAdvance(false)} />
      <ClaimDrawer open={newClaim} onClose={() => setNewClaim(false)} advances={(advances.data ?? []).filter((a) => a.status === 'PAID')} />
    </div>
  );
}

interface AdvanceForm {
  purpose: string;
  amount: number;
  neededDate?: Dayjs | null;
  settleByDate: Dayjs;
  businessTripId?: string | null;
  deductionConsent?: boolean;
}

function AdvanceDrawer({ open, onClose }: { open: boolean; onClose: () => void }) {
  const { t: te } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AdvanceForm>();
  const create = useCreateMyAdvance();
  const trips = useMyTrips();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    create.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: AdvanceForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        purpose: v.purpose.trim(),
        amount: v.amount,
        neededDate: toIsoDate(v.neededDate),
        settleByDate: toIsoDate(v.settleByDate),
        businessTripId: v.businessTripId ?? null,
        deductionConsent: !!v.deductionConsent,
      });
      fb.done(te('advances.created'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: te('common.required') }];
  return (
    <FormDrawer open={open} onClose={onClose} title={te('advances.new')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form form={form} layout="vertical">
        <Form.Item name="purpose" label={te('advances.purpose')} rules={[...required, { max: 500 }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item name="amount" label={te('common.amount')} rules={required}>
          <MoneyInput min={1} />
        </Form.Item>
        <Form.Item name="businessTripId" label={te('mine.trip')}>
          <Select
            allowClear
            loading={trips.isLoading}
            options={(trips.data ?? []).map((x) => ({
              value: x.id,
              label: `${x.destination ?? ''} ${formatDate(x.startDate)} – ${formatDate(x.endDate)}`,
            }))}
          />
        </Form.Item>
        <Form.Item name="neededDate" label={te('advances.neededDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="settleByDate" label={te('advances.settleBy')} rules={required}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="deductionConsent" valuePropName="checked">
          <Checkbox>{te('advances.consent')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

interface LineForm {
  expenseTypeId: string;
  expenseDate: Dayjs;
  amount: number;
  quantity?: number | null;
  description?: string;
  invoiceNo?: string;
  invoiceDate?: Dayjs | null;
  sellerTaxCode?: string;
  overLimitReason?: string;
}

interface ClaimForm {
  title: string;
  businessTripId?: string | null;
  cashAdvanceId?: string | null;
  lines: LineForm[];
}

function ClaimDrawer({ open, onClose, advances }: { open: boolean; onClose: () => void; advances: AdvanceView[] }) {
  const { t: te } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ClaimForm>();
  const create = useCreateMyClaim();
  const types = useMyTypes();
  const trips = useMyTrips();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    create.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [open, form]);

  const submit = async () => {
    let v: ClaimForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        title: v.title.trim(),
        businessTripId: v.businessTripId ?? null,
        cashAdvanceId: v.cashAdvanceId ?? null,
        lines: (v.lines ?? []).map((l) => ({
          expenseTypeId: l.expenseTypeId,
          expenseDate: toIsoDate(l.expenseDate) as string,
          amount: l.amount,
          quantity: l.quantity ?? null,
          description: l.description?.trim() || null,
          invoiceNo: l.invoiceNo?.trim() || null,
          invoiceDate: toIsoDate(l.invoiceDate),
          sellerTaxCode: l.sellerTaxCode?.trim() || null,
          overLimitReason: l.overLimitReason?.trim() || null,
        })),
      });
      fb.done(te('mine.claimCreated'));
      onClose();
    } catch (e) {
      if (!applyFieldErrors(form, e)) fb.failed(e);
    }
  };

  const required = [{ required: true, message: te('common.required') }];
  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={te('mine.newClaim')}
      onSubmit={() => void submit()}
      submitting={create.isPending}
      error={create.error}
      width={720}
    >
      <Form form={form} layout="vertical" initialValues={{ lines: [{}] }}>
        <Form.Item name="title" label={te('claims.titleField')} rules={[...required, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="businessTripId" label={te('mine.trip')}>
          <Select
            allowClear
            options={(trips.data ?? []).map((x) => ({
              value: x.id,
              label: `${x.destination ?? ''} ${formatDate(x.startDate)} – ${formatDate(x.endDate)}`,
            }))}
          />
        </Form.Item>
        <Form.Item name="cashAdvanceId" label={te('mine.advance')}>
          <Select
            allowClear
            options={advances.map((a) => ({ value: a.id, label: `${a.advanceNo} – ${formatMoney(a.openAmount, a.currencyCode)}` }))}
          />
        </Form.Item>
        <Form.List name="lines">
          {(fields, { add, remove }) => (
            <>
              {fields.map((f) => (
                <Card key={f.key} size="small" style={{ marginBottom: 8 }} extra={<Button type="link" danger onClick={() => remove(f.name)}>×</Button>}>
                  <Space wrap align="start">
                    <Form.Item name={[f.name, 'expenseTypeId']} label={te('mine.type')} rules={required}>
                      <Select style={{ width: 200 }} options={(types.data ?? []).map((x) => ({ value: x.id, label: x.name }))} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'expenseDate']} label={te('mine.date')} rules={required}>
                      <DatePicker format={DATE_FORMAT} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'amount']} label={te('common.amount')} rules={required}>
                      <MoneyInput min={1} style={{ width: 180 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'quantity']} label={te('mine.quantity')}>
                      <InputNumber min={0.5} step={0.5} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'invoiceNo']} label={te('mine.invoiceNo')}>
                      <Input style={{ width: 140 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'invoiceDate']} label={te('mine.invoiceDate')}>
                      <DatePicker format={DATE_FORMAT} />
                    </Form.Item>
                    <Form.Item
                      name={[f.name, 'sellerTaxCode']}
                      label={te('mine.sellerTaxCode')}
                      rules={[{ pattern: /^[0-9]{10}(-[0-9]{3})?$/, message: te('mine.sellerTaxCode') }]}
                    >
                      <Input style={{ width: 160 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'description']} label={te('mine.description')}>
                      <Input style={{ width: 240 }} />
                    </Form.Item>
                    <Form.Item name={[f.name, 'overLimitReason']} label={te('mine.overLimitReason')}>
                      <Input style={{ width: 240 }} />
                    </Form.Item>
                  </Space>
                </Card>
              ))}
              <Button onClick={() => add({})}>{te('mine.addLine')}</Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}
