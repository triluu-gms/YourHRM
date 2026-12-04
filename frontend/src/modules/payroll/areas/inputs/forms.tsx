import { Button, Col, DatePicker, Form, InputNumber, Modal, Row, Select, Table, Typography } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { EmployeeSelect, iso, PAY_NS, PayComponentSelect, type PayPeriodLookup } from '../../common';
import { TARGET_RUN_TYPES, type VariableInput } from './api';
import { useChangeInput, useEnterInputs } from './queries';
import { INPUTS_NS } from './i18n';

interface RowValues {
  employmentId?: UUID;
  componentCode?: string;
  qty?: number | null;
  rate?: number | null;
  amount?: number | null;
  effectiveDate?: Dayjs | null;
  targetRunType: string;
}

const inPeriod = (period: PayPeriodLookup) => (d: Dayjs) => d.isBefore(dayjs(period.periodStart), 'day') || d.isAfter(dayjs(period.periodEnd), 'day');

/** One amount or one quantity (× rate) per row: the server refuses a row with neither. */
const amountOrQty =
  (index: number, message: string) =>
  ({ getFieldValue }: { getFieldValue: (n: (string | number)[]) => unknown }) => ({
    validator: () =>
      getFieldValue(['rows', index, 'amount']) == null && getFieldValue(['rows', index, 'qty']) == null
        ? Promise.reject(new Error(message))
        : Promise.resolve(),
  });

/** Enters a batch of manual inputs for a period (applied at once; one batch can be rolled back as a whole). */
export function EnterInputsDrawer({ period, onClose }: { period: PayPeriodLookup; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INPUTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ rows: RowValues[] }>();
  const enter = useEnterInputs(period.id);

  const submit = async () => {
    let v: { rows: RowValues[] };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const batch = await enter.mutateAsync(
        v.rows.map((r) => ({
          employmentId: r.employmentId ?? null,
          componentCode: r.componentCode as string,
          qty: r.qty ?? null,
          rate: r.rate ?? null,
          amount: r.amount ?? null,
          effectiveDate: iso(r.effectiveDate),
          targetRunType: r.targetRunType,
          sourceType: 'MANUAL',
        })),
      );
      fb.done(ti('enter.done', { count: batch.rowCount }));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  const blank: RowValues = { targetRunType: 'REGULAR' };
  return (
    <FormDrawer open onClose={onClose} width={1200} title={ti('enter.title')} onSubmit={() => void submit()} submitting={enter.isPending} error={enter.error}>
      <Typography.Paragraph type="secondary">{ti('enter.hint')}</Typography.Paragraph>
      <Form form={form} initialValues={{ rows: [blank] }}>
        <Form.List name="rows">
          {(fields, { add, remove }) => (
            <>
              <Table
                size="small"
                pagination={false}
                rowKey="key"
                dataSource={fields}
                columns={[
                  {
                    title: ti('field.employee'),
                    width: 260,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'employmentId']} rules={[{ required: true, message: ti('enter.employeeRequired') }]} style={{ margin: 0 }}>
                        <EmployeeSelect aria-label={ti('field.employee')} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ti('field.component'),
                    width: 240,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'componentCode']} rules={[{ required: true, message: ti('enter.componentRequired') }]} style={{ margin: 0 }}>
                        <PayComponentSelect aria-label={ti('field.component')} valueKind="code" />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ti('field.qty'),
                    width: 100,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'qty']} style={{ margin: 0 }}>
                        <InputNumber aria-label={ti('field.qty')} min={0} style={{ width: '100%' }} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ti('field.rate'),
                    width: 130,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'rate']} style={{ margin: 0 }}>
                        <MoneyInput aria-label={ti('field.rate')} style={{ width: '100%' }} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ti('field.amount'),
                    width: 150,
                    render: (_, f) => (
                      <Form.Item
                        name={[f.name, 'amount']}
                        dependencies={[['rows', f.name, 'qty']]}
                        rules={[amountOrQty(f.name, ti('enter.amountOrQty'))]}
                        style={{ margin: 0 }}
                      >
                        <MoneyInput aria-label={ti('field.amount')} style={{ width: '100%' }} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ti('field.effectiveDate'),
                    width: 140,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'effectiveDate']} style={{ margin: 0 }}>
                        <DatePicker format={DATE_FORMAT} disabledDate={inPeriod(period)} style={{ width: '100%' }} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ti('field.targetRunType'),
                    width: 150,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'targetRunType']} style={{ margin: 0 }}>
                        <Select options={TARGET_RUN_TYPES.map((r) => ({ value: r, label: tp(`runType.${r}`) }))} />
                      </Form.Item>
                    ),
                  },
                  {
                    width: 40,
                    render: (_, f) =>
                      fields.length > 1 ? <Button type="text" danger icon={<DeleteOutlined />} aria-label={t('action.delete')} onClick={() => remove(f.name)} /> : null,
                  },
                ]}
              />
              <Button type="dashed" icon={<PlusOutlined />} style={{ marginTop: 8 }} onClick={() => add({ ...blank })}>
                {ti('enter.addRow')}
              </Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

interface ChangeValues {
  qty?: number | null;
  rate?: number | null;
  amount?: number | null;
  effectiveDate?: Dayjs | null;
}

/** Changes the value or date of one ACTIVE input. */
export function ChangeInputModal({ input, period, onClose }: { input: VariableInput; period: PayPeriodLookup; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INPUTS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ChangeValues>();
  const change = useChangeInput();

  const submit = async () => {
    let v: ChangeValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await change.mutateAsync({
        id: input.id,
        body: { qty: v.qty ?? null, rate: v.rate ?? null, amount: v.amount ?? null, effectiveDate: iso(v.effectiveDate), version: input.version },
      });
      fb.saved();
      onClose();
    } catch {
      // shown in the modal
    }
  };

  return (
    <Modal
      open
      onCancel={onClose}
      title={ti('change.title', { employee: `${input.employeeNo} – ${input.fullName}`, component: input.componentCode })}
      okText={t('action.save')}
      onOk={() => void submit()}
      confirmLoading={change.isPending}
    >
      {change.error ? <ProblemAlert error={change.error} style={{ marginBottom: 12 }} /> : null}
      <Form<ChangeValues>
        form={form}
        layout="vertical"
        initialValues={{
          qty: input.qty,
          rate: input.rate,
          amount: input.amount,
          effectiveDate: input.effectiveDate ? dayjs(input.effectiveDate) : null,
        }}
      >
        <Row gutter={16}>
          <Col span={8}>
            <Form.Item name="qty" label={ti('field.qty')}>
              <InputNumber min={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col span={16}>
            <Form.Item name="rate" label={ti('field.rate')}>
              <MoneyInput style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item
          name="amount"
          label={ti('field.amount')}
          dependencies={['qty']}
          rules={[
            ({ getFieldValue }) => ({
              validator: (_, value) =>
                value == null && getFieldValue('qty') == null ? Promise.reject(new Error(ti('enter.amountOrQty'))) : Promise.resolve(),
            }),
          ]}
        >
          <MoneyInput style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="effectiveDate" label={ti('field.effectiveDate')}>
          <DatePicker format={DATE_FORMAT} disabledDate={inPeriod(period)} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
