import { useState } from 'react';
import { Button, Card, Form, Input, InputNumber, Modal, Select, Space, Statistic, Tabs } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DataTable, PageHeader } from '@/shared/components';
import { formatDate, formatDateTime } from '@/shared/format';
import { ReasonModal, TenantPicker, useConsoleFeedback, useTarget } from '../console/common';
import { usePlatformRole } from '../console/session';
import { parseStatement, type CreditEntry, type DunningEvent, type PaymentRow, type StatementLine } from './api';
import { BillingProblem, BillingRoles, BillingStatus, money } from './common';
import { useCredits, useDunning, useIgnoreLine, useImportStatement, useMatchLine, usePayments, useRefund, useStatementLines } from './queries';
import { BILLING_NS } from './i18n';

/** Payments, bank reconciliation, credit balance / refunds and dunning of a tenant (BR-SAAS-016/017, D-dev1-09/14). */
export function PaymentsPage() {
  const { t } = useTranslation(BILLING_NS);
  return (
    <div>
      <PageHeader title={t('payments.title')} subTitle={t('payments.subTitle')} />
      <Tabs
        destroyOnHidden
        items={[
          { key: 'payments', label: t('payments.tab'), children: <PaymentsTab /> },
          { key: 'reconciliation', label: t('reconciliation.tab'), children: <ReconciliationTab /> },
          { key: 'credits', label: t('credits.tab'), children: <CreditsTab /> },
        ]}
      />
    </div>
  );
}

function PaymentsTab() {
  const { t } = useTranslation(BILLING_NS);
  const [tenantId, setTenantId] = useState<UUID | undefined>();
  const q = usePayments({ tenantId });
  return (
    <>
      <TenantPicker allowClear placeholder={t('field.tenant')} style={{ width: 280, marginBottom: 12 }} value={tenantId} onChange={setTenantId} />
      <DataTable<PaymentRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
          { title: t('field.invoiceNo'), dataIndex: 'invoiceNo' },
          { title: t('field.method'), dataIndex: 'method', render: (m: string) => t(`method.${m}`, { defaultValue: m }) },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: money },
          { title: t('field.reference'), key: 'ref', render: (_, r) => r.reference ?? r.providerTxnId ?? '' },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
        ]}
      />
    </>
  );
}

interface MatchForm {
  tenantId: UUID;
  invoiceId: UUID;
  note?: string;
}

function ReconciliationTab() {
  const { t } = useTranslation(BILLING_NS);
  const [status, setStatus] = useState<string | undefined>('UNMATCHED');
  const q = useStatementLines(status);
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const match = useMatchLine();
  const ignore = useIgnoreLine();
  const matching = useTarget<StatementLine>();
  const ignoring = useTarget<StatementLine>();
  const fb = useConsoleFeedback();
  const [form] = Form.useForm<MatchForm>();
  const submitMatch = async () => {
    const line = matching.target;
    if (!line) return;
    let v: MatchForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await match.mutateAsync({ lineId: line.id, tenantId: v.tenantId, invoiceId: v.invoiceId.trim(), note: v.note?.trim() });
      fb.done(t('reconciliation.matched'));
      matching.close();
    } catch {
      // shown in the modal
    }
  };
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        {canEdit ? <ImportStatement /> : null}
      </Space>
      <br />
      <Select
        allowClear
        style={{ width: 200, marginBottom: 12 }}
        value={status}
        onChange={setStatus}
        options={['UNMATCHED', 'MATCHED', 'IGNORED'].map((s) => ({ value: s, label: t(`status.${s}`) }))}
      />
      <DataTable<StatementLine>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.valueDate'), dataIndex: 'valueDate', render: formatDate },
          { title: t('field.bankTxnRef'), dataIndex: 'bankTxnRef' },
          { title: t('field.content'), dataIndex: 'content' },
          { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: money },
          { title: t('field.status'), dataIndex: 'status', render: (s: string) => <BillingStatus status={s} /> },
          {
            title: '',
            key: 'actions',
            render: (_, r) =>
              canEdit && r.status === 'UNMATCHED' ? (
                <Space>
                  <Button size="small" onClick={() => matching.open(r)}>
                    {t('reconciliation.match')}
                  </Button>
                  <Button size="small" onClick={() => ignoring.open(r)}>
                    {t('reconciliation.ignore')}
                  </Button>
                </Space>
              ) : null,
          },
        ]}
      />
      <Modal
        open={!!matching.target}
        title={t('reconciliation.match')}
        onCancel={matching.close}
        onOk={() => void submitMatch()}
        okText={t('action.confirm')}
        cancelText={t('action.cancel')}
        okButtonProps={{ loading: match.isPending }}
        destroyOnHidden
      >
        <BillingProblem error={match.error} style={{ marginBottom: 12 }} />
        <Form<MatchForm> form={form} layout="vertical" preserve={false}>
          <Form.Item name="tenantId" label={t('field.tenant')} rules={[{ required: true, message: t('validation.required') }]}>
            <TenantPicker />
          </Form.Item>
          <Form.Item name="invoiceId" label={t('field.invoiceId')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
            <Input />
          </Form.Item>
          <Form.Item name="note" label={t('field.note')}>
            <Input.TextArea rows={2} maxLength={500} />
          </Form.Item>
        </Form>
      </Modal>
      <ReasonModal
        open={!!ignoring.target}
        title={t('reconciliation.ignore')}
        onCancel={ignoring.close}
        submitting={ignore.isPending}
        error={ignore.error}
        onSubmit={(note) => {
          const line = ignoring.target;
          if (!line) return;
          ignore.mutate({ lineId: line.id, note }, { onSuccess: () => ignoring.close() });
        }}
      />
    </>
  );
}

/** Imports bank statement lines (pasted from the bank's export); lines whose content carries an invoice number match. */
function ImportStatement() {
  const { t } = useTranslation(BILLING_NS);
  const [open, setOpen] = useState(false);
  const [ref, setRef] = useState('');
  const [text, setText] = useState('');
  const run = useImportStatement();
  const fb = useConsoleFeedback();
  const parsed = parseStatement(text);
  const submit = async () => {
    try {
      const r = await run.mutateAsync({ statementRef: ref.trim(), lines: parsed.lines });
      fb.done(t('reconciliation.imported', { imported: r.imported, matched: r.matched, unmatched: r.unmatched, duplicates: r.duplicates }));
      setOpen(false);
      setText('');
      setRef('');
    } catch {
      // shown in the modal
    }
  };
  return (
    <>
      <Button onClick={() => setOpen(true)}>{t('reconciliation.import')}</Button>
      <Modal
        open={open}
        width={640}
        title={t('reconciliation.import')}
        onCancel={() => setOpen(false)}
        onOk={() => void submit()}
        okText={t('action.confirm')}
        cancelText={t('action.cancel')}
        okButtonProps={{ loading: run.isPending, disabled: !ref.trim() || parsed.lines.length === 0 || parsed.bad.length > 0 }}
        destroyOnHidden
      >
        <BillingProblem error={run.error} style={{ marginBottom: 12 }} />
        <Form layout="vertical">
          <Form.Item label={t('reconciliation.statementRef')} required>
            <Input aria-label={t('reconciliation.statementRef')} value={ref} onChange={(e) => setRef(e.target.value)} maxLength={100} />
          </Form.Item>
          <Form.Item
            label={t('reconciliation.lines')}
            extra={parsed.bad.length ? t('reconciliation.badLines', { lines: parsed.bad.join(', ') }) : t('reconciliation.linesHint', { count: parsed.lines.length })}
            validateStatus={parsed.bad.length ? 'error' : undefined}
          >
            <Input.TextArea aria-label={t('reconciliation.lines')} rows={8} value={text} onChange={(e) => setText(e.target.value)} placeholder="FT26350001;2026-12-15;10800000;YHRM INV-2026-12-0001" />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}

interface RefundForm {
  amount: number;
  reason: string;
}

function CreditsTab() {
  const { t } = useTranslation(BILLING_NS);
  const [tenantId, setTenantId] = useState<UUID | undefined>();
  const credits = useCredits(tenantId);
  const dunning = useDunning(tenantId);
  const refund = useRefund();
  const canEdit = usePlatformRole(...BillingRoles.EDIT);
  const [refunding, setRefunding] = useState(false);
  const [form] = Form.useForm<RefundForm>();
  const fb = useConsoleFeedback();
  const submit = async () => {
    if (!tenantId) return;
    let v: RefundForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await refund.mutateAsync({ tenantId, amount: v.amount, reason: v.reason.trim() });
      fb.done(t('credits.refunded'));
      setRefunding(false);
    } catch {
      // shown in the modal
    }
  };
  const balance = Number(credits.data?.balance ?? 0);
  return (
    <>
      <TenantPicker placeholder={t('field.tenant')} style={{ width: 320, marginBottom: 12 }} value={tenantId} onChange={setTenantId} aria-label={t('field.tenant')} />
      {tenantId ? (
        <>
          <Card size="small" style={{ marginBottom: 12 }}>
            <Space size="large" align="center">
              <Statistic title={t('credits.balance')} value={money(credits.data?.balance ?? 0)} />
              {canEdit ? (
                <Button disabled={balance <= 0} onClick={() => setRefunding(true)}>
                  {t('credits.refund')}
                </Button>
              ) : null}
            </Space>
          </Card>
          <DataTable<CreditEntry>
            data={credits.data?.entries}
            isLoading={credits.isLoading}
            error={credits.error}
            columns={[
              { title: t('field.createdAt'), dataIndex: 'createdAt', render: formatDateTime },
              { title: t('field.entryType'), dataIndex: 'entryType', render: (s: string) => <BillingStatus status={s} /> },
              { title: t('field.source'), dataIndex: 'source', render: (s: string | null) => (s ? t(`source.${s}`, { defaultValue: s }) : '') },
              { title: t('field.invoiceNo'), dataIndex: 'invoiceNo' },
              { title: t('field.amount'), dataIndex: 'amount', align: 'right', render: money },
              { title: t('field.note'), dataIndex: 'note' },
            ]}
          />
          <h4 style={{ marginTop: 16 }}>{t('dunning.title')}</h4>
          <DataTable<DunningEvent>
            rowKey={(r) => `${r.invoiceId}-${r.stepDay}-${r.occurredAt}`}
            data={dunning.data}
            isLoading={dunning.isLoading}
            error={dunning.error}
            columns={[
              { title: t('field.occurredAt'), dataIndex: 'occurredAt', render: formatDateTime },
              { title: t('dunning.action'), dataIndex: 'action', render: (a: string) => t(`dunningAction.${a}`, { defaultValue: a }) },
              { title: t('dunning.daysOverdue'), dataIndex: 'daysOverdue', align: 'right' },
              { title: t('dunning.outcome'), dataIndex: 'outcome' },
            ]}
          />
        </>
      ) : null}
      <Modal
        open={refunding}
        title={t('credits.refund')}
        onCancel={() => setRefunding(false)}
        onOk={() => void submit()}
        okText={t('action.confirm')}
        cancelText={t('action.cancel')}
        okButtonProps={{ loading: refund.isPending }}
        destroyOnHidden
      >
        <BillingProblem error={refund.error} style={{ marginBottom: 12 }} />
        <Form<RefundForm> form={form} layout="vertical" preserve={false}>
          <Form.Item
            name="amount"
            label={t('field.amount')}
            rules={[
              { required: true, message: t('validation.required') },
              { type: 'number', min: 1, max: balance, message: t('credits.amountRange') },
            ]}
          >
            <InputNumber style={{ width: '100%' }} min={1} />
          </Form.Item>
          <Form.Item name="reason" label={t('field.reason')} rules={[{ required: true, whitespace: true, message: t('validation.required') }]}>
            <Input.TextArea rows={3} maxLength={500} />
          </Form.Item>
        </Form>
      </Modal>
    </>
  );
}
