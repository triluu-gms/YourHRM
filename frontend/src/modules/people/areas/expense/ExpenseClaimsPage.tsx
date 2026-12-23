import { useEffect, useState } from 'react';
import { Button, Card, DatePicker, Form, Input, Select, Space, Switch, Tag } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ConfirmButton, DataTable, FormDrawer, PageHeader, useFeedback } from '@/shared/components';
import { usePermission } from '@/shared/auth';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { CLAIM_STATUSES, type AdvanceView, type ClaimView } from './api';
import { useAdvances, useClaims, usePayAdvance, useRequestOverdueDeductions } from './queries';
import { EXPENSE_NS } from './i18n';

const COLOR: Record<string, string> = { APPROVED: 'green', PAID: 'blue', SETTLED: 'green', REJECTED: 'red', DEDUCTION_REQUESTED: 'orange' };

/** HR / finance view of expense claims and cash advances (BR-PPL-111/112): pay advances, send overdue ones to payroll. */
export function ExpenseClaimsPage() {
  const { t } = useTranslation();
  const { t: te } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.EXPENSE_UPDATE);
  const [claimStatus, setClaimStatus] = useState<string | undefined>();
  const [overdueOnly, setOverdueOnly] = useState(false);
  const claims = useClaims(claimStatus);
  const advances = useAdvances(undefined, overdueOnly);
  const deduct = useRequestOverdueDeductions();
  const [paying, setPaying] = useState<AdvanceView | null>(null);

  const doDeduct = async () => {
    try {
      const sent = await deduct.mutateAsync();
      fb.done(te('advances.deducted', { count: sent.length }));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader title={te('claims.title')} />
      <Space direction="vertical" size="large" style={{ width: '100%' }}>
        <Card
          title={te('claims.title')}
          extra={
            <Select
              allowClear
              style={{ width: 180 }}
              placeholder={te('common.status')}
              value={claimStatus}
              onChange={setClaimStatus}
              options={CLAIM_STATUSES.map((s) => ({ value: s, label: te(`statuses.${s}`) }))}
            />
          }
        >
          <DataTable<ClaimView>
            data={claims.data}
            isLoading={claims.isLoading}
            error={claims.error}
            locale={{ emptyText: te('claims.empty') }}
            columns={[
              { title: te('claims.no'), dataIndex: 'claimNo' },
              { title: te('common.employee'), key: 'emp', render: (_, c) => `${c.employeeNo} – ${c.employeeName}` },
              { title: te('claims.titleField'), dataIndex: 'title' },
              { title: te('claims.total'), key: 'total', align: 'right', render: (_, c) => formatMoney(c.totalAmount, c.currencyCode) },
              {
                title: te('claims.offset'),
                key: 'offset',
                align: 'right',
                render: (_, c) => (c.advanceOffsetAmount ? formatMoney(c.advanceOffsetAmount, c.currencyCode) : '—'),
              },
              { title: te('claims.payable'), key: 'payable', align: 'right', render: (_, c) => formatMoney(c.payableAmount, c.currencyCode) },
              {
                title: te('claims.receivable'),
                key: 'receivable',
                align: 'right',
                render: (_, c) => (c.receivableAmount ? formatMoney(c.receivableAmount, c.currencyCode) : '—'),
              },
              { title: te('common.status'), dataIndex: 'status', render: (v: string) => <Tag color={COLOR[v]}>{te(`statuses.${v}`)}</Tag> },
            ]}
          />
        </Card>
        <Card
          title={te('advances.title')}
          extra={
            <Space>
              <Switch checked={overdueOnly} onChange={setOverdueOnly} /> {te('advances.overdueOnly')}
              {canUpdate && (
                <ConfirmButton title={te('advances.deduct')} onConfirm={doDeduct}>
                  {te('advances.deduct')}
                </ConfirmButton>
              )}
            </Space>
          }
        >
          <DataTable<AdvanceView>
            data={advances.data}
            isLoading={advances.isLoading}
            error={advances.error}
            locale={{ emptyText: te('advances.empty') }}
            columns={[
              { title: te('advances.no'), dataIndex: 'advanceNo' },
              { title: te('common.employee'), key: 'emp', render: (_, a) => `${a.employeeNo} – ${a.employeeName}` },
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
                  canUpdate && a.status === 'APPROVED' ? (
                    <Button type="link" size="small" onClick={() => setPaying(a)}>
                      {te('advances.pay')}
                    </Button>
                  ) : null,
              },
            ]}
          />
        </Card>
      </Space>
      <PayDrawer advance={paying} onClose={() => setPaying(null)} />
    </div>
  );
}

function PayDrawer({ advance, onClose }: { advance: AdvanceView | null; onClose: () => void }) {
  const { t: te } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ paidDate: Dayjs; reference?: string }>();
  const pay = usePayAdvance();

  useEffect(() => {
    if (!advance) return;
    form.setFieldsValue({ paidDate: dayjs(), reference: undefined });
    pay.reset();
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer (re)opens
  }, [advance, form]);

  const submit = async () => {
    if (!advance) return;
    let v: { paidDate: Dayjs; reference?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await pay.mutateAsync({ id: advance.id, paidDate: toIsoDate(v.paidDate) as string, reference: v.reference?.trim(), version: advance.version });
      fb.done(te('advances.paid'));
      onClose();
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <FormDrawer
      open={advance !== null}
      onClose={onClose}
      title={te('advances.pay')}
      onSubmit={() => void submit()}
      submitting={pay.isPending}
      error={pay.error}
      width={420}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="paidDate" label={te('advances.paidDate')} rules={[{ required: true, message: te('common.required') }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="reference" label={te('advances.reference')} rules={[{ max: 100 }]}>
          <Input />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
