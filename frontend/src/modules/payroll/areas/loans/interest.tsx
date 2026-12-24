import { Alert, Button, Card, Form, InputNumber, Select, Space, Statistic, Table } from 'antd';
import { useTranslation } from 'react-i18next';
import { usePermission } from '@/shared/auth';
import { ConfirmButton, ProblemAlert, useFeedback } from '@/shared/components';
import { formatDate, formatMoney } from '@/shared/format';
import { PayComponentSelect, runMonth } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { INTEREST_METHODS, type InterestReschedule, type InterestRow, type Loan } from './api';
import { useLoanInterest, useRemoveInterest, useSetInterest } from './queries';
import { LOANS_NS } from './i18n';

interface TermValues {
  method: string;
  annualRatePct: number;
  benchmarkRatePct?: number | null;
  componentCode: string;
}

/**
 * Interest of a loan (BR-PAY-091 P2): terms set while the loan is DRAFT (reducing balance or flat, % per year), the
 * interest of each instalment recovered on its own payslip line, and the preferential-rate benefit for information.
 */
export function InterestPanel({ loan }: { loan: Loan }) {
  const { t } = useTranslation(LOANS_NS);
  const fb = useFeedback();
  const canUpdate = usePermission(P.LOAN_UPDATE);
  const q = useLoanInterest(loan.id);
  const save = useSetInterest(loan.id);
  const remove = useRemoveInterest(loan.id);
  const [form] = Form.useForm<TermValues>();
  if (loan.loanType !== 'LOAN') return null;
  const v = q.data;
  const editable = canUpdate && loan.status === 'DRAFT';

  const submit = async () => {
    let values: TermValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({ ...values, benchmarkRatePct: values.benchmarkRatePct ?? null });
      fb.done(t('interest.saved'));
    } catch {
      // shown below
    }
  };

  return (
    <Card size="small" title={t('interest.title')} style={{ marginTop: 16 }}>
      {q.error ? <ProblemAlert error={q.error} /> : null}
      {save.error ? <ProblemAlert error={save.error} style={{ marginBottom: 12 }} /> : null}
      {v?.method ? (
        <>
          <Space wrap size="large" style={{ marginBottom: 12 }}>
            <Statistic title={t('interest.method')} value={t(`interestMethod.${v.method}`, { defaultValue: v.method })} />
            <Statistic title={t('interest.rate')} value={`${v.annualRatePct ?? ''} %`} />
            <Statistic title={t('interest.total')} value={formatMoney(v.totalInterest)} />
            <Statistic title={t('interest.paid')} value={formatMoney(v.paidInterest)} />
            <Statistic title={t('interest.open')} value={formatMoney(v.openInterest)} />
          </Space>
          {v.benchmarkRatePct != null ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginBottom: 12 }}
              message={t('interest.benefit', { amount: formatMoney(v.totalBenefit), rate: v.benchmarkRatePct })}
            />
          ) : null}
          <Table<InterestRow>
            size="small"
            rowKey="installmentNo"
            pagination={false}
            dataSource={v.schedule}
            columns={[
              { title: '#', dataIndex: 'installmentNo', width: 60 },
              { title: t('field.dueMonth'), dataIndex: 'dueMonth', render: (d: string) => runMonth(d) },
              { title: t('interest.amount'), dataIndex: 'interest', align: 'right', render: (x: number) => formatMoney(x) },
              { title: t('interest.paid'), dataIndex: 'paid', align: 'right', render: (x: number) => formatMoney(x) },
              { title: t('interest.benefitColumn'), dataIndex: 'benefit', align: 'right', render: (x: number) => formatMoney(x) },
              { title: t('field.status'), dataIndex: 'status', render: (s: string) => t(`interestStatus.${s}`, { defaultValue: s }) },
            ]}
          />
          {v.reschedules?.length ? (
            <Table<InterestReschedule>
              size="small"
              rowKey="id"
              pagination={false}
              style={{ marginTop: 12 }}
              title={() => t('interest.reschedules')}
              dataSource={v.reschedules}
              columns={[
                { title: t('interest.repaymentDate'), dataIndex: 'repaymentDate', render: (d: string) => formatDate(d) },
                { title: t('interest.repaymentAmount'), dataIndex: 'repaymentAmount', align: 'right', render: (x: number) => formatMoney(x) },
                { title: t('interest.fromMonth'), dataIndex: 'fromMonth', render: (d: string) => runMonth(d) },
                { title: t('interest.before'), dataIndex: 'interestBefore', align: 'right', render: (x: number) => formatMoney(x) },
                { title: t('interest.after'), dataIndex: 'interestAfter', align: 'right', render: (x: number) => formatMoney(x) },
              ]}
            />
          ) : null}
          {editable ? (
            <ConfirmButton
              danger
              style={{ marginTop: 12 }}
              title={t('interest.removeConfirm')}
              onConfirm={async () => {
                try {
                  await remove.mutateAsync(undefined);
                  fb.done(t('interest.removed'));
                } catch (e) {
                  fb.failed(e);
                }
              }}
            >
              {t('interest.remove')}
            </ConfirmButton>
          ) : null}
        </>
      ) : (
        <Alert type="info" showIcon style={{ marginBottom: editable ? 12 : 0 }} message={t('interest.none')} />
      )}
      {editable ? (
        <Form<TermValues> form={form} layout="inline" initialValues={{ method: 'REDUCING' }} style={{ marginTop: 12, rowGap: 8 }}>
          <Form.Item name="method" label={t('interest.method')} rules={[{ required: true }]}>
            <Select style={{ width: 180 }} options={INTEREST_METHODS.map((m) => ({ value: m, label: t(`interestMethod.${m}`) }))} />
          </Form.Item>
          <Form.Item name="annualRatePct" label={t('interest.rate')} rules={[{ required: true, message: t('interest.rateRequired') }]}>
            <InputNumber<number> min={0.0001} max={100} step={0.5} addonAfter="%" style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="benchmarkRatePct" label={t('interest.benchmark')} tooltip={t('interest.benchmarkHint')}>
            <InputNumber<number> min={0} max={100} step={0.5} addonAfter="%" style={{ width: 140 }} />
          </Form.Item>
          <Form.Item name="componentCode" label={t('field.component')} rules={[{ required: true, message: t('interest.componentRequired') }]}>
            <PayComponentSelect valueKind="code" types={['DEDUCTION']} style={{ width: 220 }} />
          </Form.Item>
          <Form.Item>
            <Button type="primary" loading={save.isPending} onClick={() => void submit()}>
              {v?.method ? t('interest.update') : t('interest.set')}
            </Button>
          </Form.Item>
        </Form>
      ) : null}
    </Card>
  );
}
