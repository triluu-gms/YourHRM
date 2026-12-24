import { useState } from 'react';
import { Button, DatePicker, Descriptions, Form, Input, Modal, Typography } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, MoneyInput, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { ISO_DATE } from '@/shared/format';
import { StatutoryBar, useStatutoryChoice } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { statutory2Api as api, type SiEmployeeDebt, type SiLiabilityMonth, type SiPayment } from './api';
import { useS2Mutation, useSiDebtReport, useSiEmployeeDebts, useSiPayments } from './queries';
import { money, monthLabel, ReasonModal, S2Tag } from './components';
import { S2_NS } from './i18n';

interface PaymentForm {
  contributionMonth: Dayjs;
  paidOn: Dayjs;
  amount: number;
  reference?: string;
  note?: string;
}

/** SI liabilities of a legal entity per month: payable, paid to VSS, outstanding, interest and employee arrears (BR-PAY-049). */
export function SiDebtPage() {
  const { t } = useTranslation(S2_NS);
  const fb = useFeedback();
  const choice = useStatutoryChoice();
  const from = `${choice.year}-01-01` as ISODate;
  const to = `${choice.year}-12-01` as ISODate;
  const report = useSiDebtReport(choice.legalEntityId, from, to);
  const payments = useSiPayments(choice.legalEntityId, from, to);
  const debts = useSiEmployeeDebts(choice.legalEntityId);
  const record = useS2Mutation(api.siPaymentRecord);
  const cancelPayment = useS2Mutation(api.siPaymentCancel);
  const waive = useS2Mutation(api.siDebtWaive);
  const [adding, setAdding] = useState(false);
  const [cancelling, setCancelling] = useState<SiPayment | null>(null);
  const [waiving, setWaiving] = useState<SiEmployeeDebt | null>(null);
  const [form] = Form.useForm<PaymentForm>();
  const r = report.data;

  const submitPayment = () =>
    form.validateFields().then((v) =>
      record
        .mutateAsync({
          legalEntityId: choice.legalEntityId as string,
          contributionMonth: v.contributionMonth.startOf('month').format(ISO_DATE) as ISODate,
          paidOn: v.paidOn.format(ISO_DATE) as ISODate,
          amount: v.amount,
          reference: v.reference?.trim() || null,
          note: v.note?.trim() || null,
        })
        .then(() => {
          setAdding(false);
          fb.saved();
        }),
    );

  return (
    <div>
      <PageHeader
        title={t('siDebt.title')}
        subTitle={t('siDebt.subTitle')}
        extra={
          <PermissionGate anyOf={P.SI_DEBT_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} disabled={!choice.legalEntityId} onClick={() => setAdding(true)}>
              {t('siDebt.recordPayment')}
            </Button>
          </PermissionGate>
        }
      >
        <StatutoryBar choice={choice} mode="year" />
      </PageHeader>
      {r ? (
        <Descriptions size="small" column={3} style={{ marginBottom: 12 }}>
          <Descriptions.Item label={t('field.payable')}>{money(r.payable)}</Descriptions.Item>
          <Descriptions.Item label={t('field.paid')}>{money(r.paid)}</Descriptions.Item>
          <Descriptions.Item label={t('field.outstanding')}>{money(r.outstanding)}</Descriptions.Item>
          <Descriptions.Item label={t('field.interest')}>{money(r.interest)}</Descriptions.Item>
          <Descriptions.Item label={t('field.retroInterest')}>{money(r.retroInterest)}</Descriptions.Item>
          <Descriptions.Item label={t('field.employeeArrears')}>{money(r.employeeArrears)}</Descriptions.Item>
        </Descriptions>
      ) : null}
      <DataTable<SiLiabilityMonth>
        rowKey="month"
        data={r?.months ?? []}
        isLoading={report.isLoading}
        error={report.error}
        locale={{ emptyText: t('siDebt.empty') }}
        columns={[
          { title: t('field.month'), dataIndex: 'month', render: monthLabel },
          { title: t('field.payable'), dataIndex: 'payable', align: 'right', render: money },
          { title: t('field.paid'), dataIndex: 'paid', align: 'right', render: money },
          { title: t('field.outstanding'), dataIndex: 'outstanding', align: 'right', render: money },
          { title: t('field.lateDays'), dataIndex: 'lateDays', align: 'right' },
          { title: t('field.interest'), dataIndex: 'interest', align: 'right', render: money },
          { title: t('field.retroInterest'), dataIndex: 'retroInterest', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>{t('siDebt.payments')}</Typography.Title>
      <DataTable<SiPayment>
        rowKey="id"
        data={payments.data ?? []}
        isLoading={payments.isLoading}
        error={payments.error}
        columns={[
          { title: t('field.month'), dataIndex: 'contributionMonth', render: monthLabel },
          { title: t('field.paidOn'), dataIndex: 'paidOn' },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: money },
          { title: t('field.reference'), dataIndex: 'reference' },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
          {
            title: '',
            key: 'actions',
            render: (_, p) =>
              p.status === 'ACTIVE' ? (
                <PermissionGate anyOf={P.SI_DEBT_UPDATE}>
                  <Button size="small" danger onClick={() => setCancelling(p)}>{t('action.cancel')}</Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <Typography.Title level={5} style={{ marginTop: 16 }}>{t('siDebt.employeeDebts')}</Typography.Title>
      <DataTable<SiEmployeeDebt>
        rowKey="id"
        data={debts.data ?? []}
        isLoading={debts.isLoading}
        error={debts.error}
        columns={[
          { title: t('field.employee'), key: 'emp', render: (_, d) => `${d.employeeNo ?? ''} ${d.fullName ?? ''}`.trim() },
          { title: t('field.originMonth'), dataIndex: 'originMonth', render: monthLabel },
          { title: t('field.owed'), dataIndex: 'owed', align: 'right', render: money },
          { title: t('field.recovered'), dataIndex: 'recovered', align: 'right', render: money },
          { title: t('field.remaining'), dataIndex: 'remaining', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (v: string) => <S2Tag status={v} /> },
          {
            title: '',
            key: 'actions',
            render: (_, d) =>
              d.status === 'OPEN' ? (
                <PermissionGate anyOf={P.SI_DEBT_UPDATE}>
                  <Button size="small" onClick={() => setWaiving(d)}>{t('siDebt.waive')}</Button>
                </PermissionGate>
              ) : null,
          },
        ]}
      />
      <Modal title={t('siDebt.recordPayment')} open={adding} onCancel={() => setAdding(false)} onOk={() => void submitPayment().catch(() => undefined)}
        okText={t('action.save')} confirmLoading={record.isPending} destroyOnHidden>
        {record.error ? <ProblemAlert error={record.error} style={{ marginBottom: 12 }} /> : null}
        <Form form={form} layout="vertical" preserve={false} initialValues={{ contributionMonth: dayjs().startOf('month'), paidOn: dayjs() }}>
          <Form.Item name="contributionMonth" label={t('field.month')} rules={[{ required: true }]}>
            <DatePicker picker="month" format="MM/YYYY" style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="paidOn" label={t('field.paidOn')} rules={[{ required: true }]}>
            <DatePicker format="DD/MM/YYYY" style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="amount" label={t('field.amount')} rules={[{ required: true }]}>
            <MoneyInput style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="reference" label={t('field.reference')}>
            <Input />
          </Form.Item>
          <Form.Item name="note" label={t('field.note')}>
            <Input.TextArea rows={2} />
          </Form.Item>
        </Form>
      </Modal>
      <ReasonModal title={t('siDebt.cancelPayment')} open={!!cancelling} error={cancelPayment.error} submitting={cancelPayment.isPending}
        onClose={() => setCancelling(null)}
        onSubmit={(reason) => cancelling && cancelPayment.mutateAsync({ id: cancelling.id, reason, version: cancelling.version }).then(() => setCancelling(null))} />
      <ReasonModal title={t('siDebt.waive')} open={!!waiving} error={waive.error} submitting={waive.isPending}
        onClose={() => setWaiving(null)}
        onSubmit={(reason) => waiving && waive.mutateAsync({ id: waiving.id, reason, version: waiving.version }).then(() => setWaiving(null))} />
    </div>
  );
}
