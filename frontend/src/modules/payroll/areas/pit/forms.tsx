import { Alert, Checkbox, DatePicker, Form, Input, InputNumber, Modal, Radio, Select, type SelectProps } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { clean, EmployeeSelect, iso, LegalEntitySelect } from '../../common';
import {
  casualApi,
  ID_DOC_TYPES,
  OTHER_INCOME,
  pitApi,
  RESIDENCIES,
  type Authorisation,
  type CasualPayee,
  type CasualPayment,
  type Certificate,
  type CertificateSeries,
  type FinalisationLine,
} from './api';
import { useCasualPayees, usePitMutation } from './queries';
import { PIT_NS } from './i18n';

/** Casual payees (active ones, plus the current value). */
export function CasualPayeeSelect(props: Omit<SelectProps<UUID>, 'options' | 'loading'>) {
  const q = useCasualPayees({});
  const options = (q.data ?? [])
    .filter((p) => p.status === 'ACTIVE' || p.id === props.value)
    .map((p) => ({ value: p.id, label: p.taxCodeLast4 ? `${p.fullName} (…${p.taxCodeLast4})` : p.fullName }));
  return <Select<UUID> showSearch optionFilterProp="label" allowClear loading={q.isLoading} options={options} {...props} />;
}

/** Records the e-filing reference of a return the user submitted on the tax portal. */
export function SubmittedModal({ title, onSubmit, onClose }: { title: string; onSubmit: (ref: string | null) => Promise<unknown>; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ ref?: string }>();
  const m = usePitMutation((ref: string | null) => onSubmit(ref));
  const submit = async () => {
    const v = await form.validateFields();
    try {
      await m.mutateAsync(clean(v.ref));
      fb.done(tt('submitted.done'));
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <Modal open title={title} okText={t('action.save')} cancelText={t('action.cancel')} onOk={() => void submit()} confirmLoading={m.isPending} onCancel={onClose}>
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="ref" label={tt('submitted.ref')} extra={tt('submitted.refHint')}>
          <Input />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Settles the refund / extra withholding of a finalisation line: paid by a run (INCLUDED) or otherwise (SETTLED). */
export function LineAdjustModal({ line, onClose }: { line: FinalisationLine; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ status: string; runId?: string; note?: string }>();
  const status = Form.useWatch('status', form) ?? 'INCLUDED';
  const m = usePitMutation((b: { status: string; runId: string | null; note: string | null }) => pitApi.adjustLine(line.id, b));
  const submit = async () => {
    let v: { status: string; runId?: string; note?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync({ status: v.status, runId: v.status === 'INCLUDED' ? (clean(v.runId) ?? null) : null, note: clean(v.note) });
      fb.saved();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <Modal
      open
      title={tt('finalisation.adjustTitle', { name: line.fullName ?? line.employeeNo ?? '' })}
      okText={t('action.save')}
      cancelText={t('action.cancel')}
      onOk={() => void submit()}
      confirmLoading={m.isPending}
      onCancel={onClose}
    >
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ status: 'INCLUDED' }}>
        <Form.Item name="status" label={tt('finalisation.adjustHow')}>
          <Radio.Group
            options={[
              { value: 'INCLUDED', label: tt('status.INCLUDED') },
              { value: 'SETTLED', label: tt('status.SETTLED') },
            ]}
          />
        </Form.Item>
        {status === 'INCLUDED' ? (
          <Form.Item
            name="runId"
            label={tt('finalisation.runId')}
            extra={tt('finalisation.runIdHint')}
            rules={[{ required: true, whitespace: true, message: tt('finalisation.runIdRequired') }]}
          >
            <Input />
          </Form.Item>
        ) : null}
        <Form.Item
          name="note"
          label={tt('field.note')}
          rules={status === 'SETTLED' ? [{ required: true, whitespace: true, message: tt('finalisation.noteRequired') }] : []}
        >
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Lets C&B treat an employee as eligible (or not) against the evaluation, with a note. */
export function OverrideModal({ auth, onClose }: { auth: Authorisation; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ override: boolean; note?: string }>();
  const m = usePitMutation((b: { override: boolean; note: string | null }) => pitApi.overrideAuthorisation(auth.id, b));
  const submit = async () => {
    let v: { override: boolean; note?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync({ override: v.override, note: clean(v.note) });
      fb.saved();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <Modal open title={tt('auth.overrideTitle', { name: auth.fullName ?? '' })} okText={t('action.save')} cancelText={t('action.cancel')} onOk={() => void submit()} confirmLoading={m.isPending} onCancel={onClose}>
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ override: !auth.override, note: auth.overrideNote ?? undefined }}>
        <Form.Item name="override" valuePropName="checked">
          <Checkbox>{tt('auth.overrideLabel')}</Checkbox>
        </Form.Item>
        <Form.Item name="note" label={tt('field.note')} rules={[{ required: true, whitespace: true, message: tt('finalisation.noteRequired') }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

/** Records an employee's authorisation (or refusal) given on paper. */
export function DecisionModal({ legalEntityId, taxYear, onClose }: { legalEntityId: UUID; taxYear: number; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ employmentId: UUID; decision: string; otherIncome?: string }>();
  const decision = Form.useWatch('decision', form) ?? 'AUTHORISE';
  const m = usePitMutation(pitApi.decide);
  const submit = async () => {
    let v: { employmentId: UUID; decision: string; otherIncome?: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const r = await m.mutateAsync({
        employmentId: v.employmentId,
        taxYear,
        decision: v.decision,
        otherIncome: v.decision === 'AUTHORISE' ? (v.otherIncome ?? null) : null,
        stepUpRef: null,
      });
      if (r.status === 'NOT_ELIGIBLE') fb.done(tt('auth.notEligibleSaved'));
      else fb.saved();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <Modal open title={tt('auth.recordTitle', { year: taxYear })} okText={t('action.save')} cancelText={t('action.cancel')} onOk={() => void submit()} confirmLoading={m.isPending} onCancel={onClose}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tt('auth.recordHint')} />
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ decision: 'AUTHORISE', otherIncome: 'NONE' }}>
        <Form.Item name="employmentId" label={tt('field.employee')} rules={[{ required: true, message: tt('field.employeeRequired') }]}>
          <EmployeeSelect legalEntityId={legalEntityId} />
        </Form.Item>
        <Form.Item name="decision" label={tt('auth.decision')}>
          <Radio.Group
            options={[
              { value: 'AUTHORISE', label: tt('auth.AUTHORISE') },
              { value: 'DECLINE', label: tt('auth.DECLINE') },
            ]}
          />
        </Form.Item>
        {decision === 'AUTHORISE' ? (
          <Form.Item name="otherIncome" label={tt('auth.otherIncome')}>
            <Select options={OTHER_INCOME.map((o) => ({ value: o, label: tt(`otherIncome.${o}`) }))} />
          </Form.Item>
        ) : null}
      </Form>
    </Modal>
  );
}

interface CommitmentValues {
  payeeKind: string;
  employmentId?: UUID;
  casualPayeeId?: UUID;
  taxYear: number;
  estimatedIncome: number;
}

/** Records an 08/CK commitment received on paper (the employee submits theirs on ESS). */
export function CommitmentDrawer({ taxYear, onClose }: { taxYear: number; onClose: () => void }) {
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CommitmentValues>();
  const kind = Form.useWatch('payeeKind', form) ?? 'EMPLOYEE';
  const m = usePitMutation(pitApi.submitCommitment);
  const submit = async () => {
    let v: CommitmentValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync({
        payeeKind: v.payeeKind,
        employmentId: v.payeeKind === 'EMPLOYEE' ? (v.employmentId ?? null) : null,
        casualPayeeId: v.payeeKind === 'CASUAL' ? (v.casualPayeeId ?? null) : null,
        taxYear: v.taxYear,
        estimatedIncome: v.estimatedIncome,
        stepUpRef: null,
      });
      fb.created();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={tt('commitments.createTitle')} onSubmit={() => void submit()} submitting={m.isPending} error={m.error}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tt('commitments.createHint')} />
      <Form<CommitmentValues> form={form} layout="vertical" initialValues={{ payeeKind: 'EMPLOYEE', taxYear }}>
        <Form.Item name="payeeKind" label={tt('field.payeeKind')}>
          <Radio.Group
            options={[
              { value: 'EMPLOYEE', label: tt('payeeKind.EMPLOYEE') },
              { value: 'CASUAL', label: tt('payeeKind.CASUAL') },
            ]}
          />
        </Form.Item>
        {kind === 'EMPLOYEE' ? (
          <Form.Item name="employmentId" label={tt('field.employee')} rules={[{ required: true, message: tt('field.employeeRequired') }]}>
            <EmployeeSelect />
          </Form.Item>
        ) : (
          <Form.Item name="casualPayeeId" label={tt('field.payee')} rules={[{ required: true, message: tt('field.payeeRequired') }]}>
            <CasualPayeeSelect />
          </Form.Item>
        )}
        <Form.Item name="taxYear" label={tt('field.taxYear')} rules={[{ required: true }]}>
          <InputNumber min={2000} max={2100} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="estimatedIncome" label={tt('field.estimatedIncome')} rules={[{ required: true, message: tt('commitments.estimateRequired') }]}>
          <MoneyInput />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** A new certificate series (template code + symbol) of a legal entity. */
export function SeriesModal({ legalEntityId, onClose }: { legalEntityId: UUID; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ templateCode: string; symbol: string }>();
  const m = usePitMutation(pitApi.createSeries);
  const submit = async () => {
    let v: { templateCode: string; symbol: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync({ legalEntityId, templateCode: v.templateCode.trim(), symbol: v.symbol.trim().toUpperCase() });
      fb.created();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <Modal open title={tt('certificates.newSeries')} okText={t('action.save')} cancelText={t('action.cancel')} onOk={() => void submit()} confirmLoading={m.isPending} onCancel={onClose}>
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="templateCode" label={tt('field.templateCode')} rules={[{ required: true, whitespace: true, message: tt('certificates.templateRequired') }]}>
          <Input placeholder="CTT56" />
        </Form.Item>
        <Form.Item
          name="symbol"
          label={tt('field.symbol')}
          extra={tt('certificates.symbolHint')}
          rules={[
            { required: true, whitespace: true, message: tt('certificates.symbolRequired') },
            { pattern: /^[A-Za-z0-9/-]{1,20}$/, message: tt('certificates.symbolHint') },
          ]}
        >
          <Input placeholder="AA/2026/T" />
        </Form.Item>
      </Form>
    </Modal>
  );
}

interface IssueValues {
  seriesId: UUID;
  recipientKind: string;
  employmentId?: UUID;
  casualPayeeId?: UUID;
  taxYear: number;
  months?: [Dayjs, Dayjs] | null;
  issueDate?: Dayjs | null;
}

/** Issues a withholding certificate (or a replacement of `replaces`). */
export function IssueDrawer({
  legalEntityId,
  taxYear,
  series,
  replaces,
  onClose,
}: {
  legalEntityId: UUID;
  taxYear: number;
  series: CertificateSeries[];
  replaces?: Certificate | null;
  onClose: () => void;
}) {
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<IssueValues>();
  const kind = Form.useWatch('recipientKind', form) ?? replaces?.recipientKind ?? 'EMPLOYEE';
  const m = usePitMutation(pitApi.issueCertificate);
  const active = series.filter((s) => s.status === 'ACTIVE');
  const submit = async () => {
    let v: IssueValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync({
        seriesId: v.seriesId,
        recipientKind: v.recipientKind,
        employmentId: v.recipientKind === 'EMPLOYEE' ? (v.employmentId ?? null) : null,
        casualPayeeId: v.recipientKind === 'CASUAL' ? (v.casualPayeeId ?? null) : null,
        taxYear: v.taxYear,
        fromMonth: v.months ? iso(v.months[0].startOf('month')) : null,
        toMonth: v.months ? iso(v.months[1].startOf('month')) : null,
        issueDate: iso(v.issueDate),
        replacesId: replaces?.id ?? null,
      });
      fb.created();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <FormDrawer
      open
      onClose={onClose}
      title={replaces ? tt('certificates.replaceTitle', { number: replaces.number }) : tt('certificates.issueTitle')}
      onSubmit={() => void submit()}
      submitting={m.isPending}
      error={m.error}
    >
      <Form<IssueValues>
        form={form}
        layout="vertical"
        initialValues={{
          seriesId: active[0]?.id,
          recipientKind: replaces?.recipientKind ?? 'EMPLOYEE',
          employmentId: replaces?.employmentId ?? undefined,
          casualPayeeId: replaces?.casualPayeeId ?? undefined,
          taxYear: replaces?.taxYear ?? taxYear,
          months: replaces ? [dayjs(replaces.fromMonth), dayjs(replaces.toMonth)] : null,
          issueDate: dayjs(),
        }}
      >
        <Form.Item name="seriesId" label={tt('field.series')} rules={[{ required: true, message: tt('certificates.seriesRequired') }]}>
          <Select options={active.map((s) => ({ value: s.id, label: `${s.templateCode} · ${s.symbol}` }))} />
        </Form.Item>
        <Form.Item name="recipientKind" label={tt('field.payeeKind')}>
          <Radio.Group
            disabled={!!replaces}
            options={[
              { value: 'EMPLOYEE', label: tt('payeeKind.EMPLOYEE') },
              { value: 'CASUAL', label: tt('payeeKind.CASUAL') },
            ]}
          />
        </Form.Item>
        {kind === 'EMPLOYEE' ? (
          <Form.Item name="employmentId" label={tt('field.employee')} rules={[{ required: true, message: tt('field.employeeRequired') }]}>
            <EmployeeSelect legalEntityId={legalEntityId} disabled={!!replaces} />
          </Form.Item>
        ) : (
          <Form.Item name="casualPayeeId" label={tt('field.payee')} rules={[{ required: true, message: tt('field.payeeRequired') }]}>
            <CasualPayeeSelect disabled={!!replaces} />
          </Form.Item>
        )}
        <Form.Item name="taxYear" label={tt('field.taxYear')} rules={[{ required: true }]}>
          <InputNumber min={2000} max={2100} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="months" label={tt('field.months')} extra={tt('certificates.monthsHint')}>
          <DatePicker.RangePicker picker="month" format="MM/YYYY" style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="issueDate" label={tt('field.issueDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

/** Cancels an issued certificate; the reason is required. */
export function CancelCertificateModal({ certificate, onClose }: { certificate: Certificate; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ reason: string }>();
  const m = usePitMutation((reason: string) => pitApi.cancelCertificate(certificate.id, reason));
  const submit = async () => {
    let v: { reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync(v.reason.trim());
      fb.done(tt('certificates.cancelled'));
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <Modal
      open
      title={tt('certificates.cancelTitle', { number: certificate.number })}
      okText={tt('certificates.cancel')}
      okButtonProps={{ danger: true }}
      cancelText={t('action.cancel')}
      onOk={() => void submit()}
      confirmLoading={m.isPending}
      onCancel={onClose}
    >
      <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={tt('certificates.cancelHint')} />
      {m.error ? <ProblemAlert error={m.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="reason" label={tt('field.reason')} rules={[{ required: true, whitespace: true, message: tt('field.reasonRequired') }]}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

interface PayeeValues {
  fullName: string;
  idDocType?: string;
  nationalId?: string;
  taxCode?: string;
  residency: string;
  address?: string;
  email?: string;
  bankCode?: string;
  accountNo?: string;
  status?: string;
}

/** Creates or edits a casual payee. Stored identifiers are never sent back: leave them empty to keep them. */
export function PayeeDrawer({ payee, onClose }: { payee?: CasualPayee | null; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<PayeeValues>();
  const m = usePitMutation((v: PayeeValues) => {
    const body = {
      fullName: v.fullName.trim(),
      idDocType: v.idDocType ?? null,
      nationalId: clean(v.nationalId),
      taxCode: clean(v.taxCode),
      residency: v.residency,
      address: clean(v.address),
      email: clean(v.email),
      bankCode: clean(v.bankCode),
      accountNo: clean(v.accountNo),
      hrPersonId: payee?.hrPersonId ?? null,
      status: payee ? (v.status ?? payee.status) : null,
      version: payee?.version ?? null,
    };
    return payee ? casualApi.updatePayee(payee.id, body) : casualApi.createPayee(body);
  });
  const submit = async () => {
    let v: PayeeValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync(v);
      if (payee) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown
    }
  };
  const keep = payee ? tt('casual.keepHint') : undefined;
  return (
    <FormDrawer open onClose={onClose} title={payee ? tt('casual.editPayee', { name: payee.fullName }) : tt('casual.newPayee')} onSubmit={() => void submit()} submitting={m.isPending} error={m.error}>
      <Form<PayeeValues>
        form={form}
        layout="vertical"
        initialValues={
          payee
            ? {
                fullName: payee.fullName,
                idDocType: payee.idDocType ?? undefined,
                residency: payee.residency,
                address: payee.address ?? undefined,
                email: payee.email ?? undefined,
                bankCode: payee.bankCode ?? undefined,
                status: payee.status,
              }
            : { residency: 'RESIDENT', idDocType: 'CCCD' }
        }
      >
        <Form.Item name="fullName" label={tt('field.fullName')} rules={[{ required: true, whitespace: true, message: tt('casual.nameRequired') }]}>
          <Input />
        </Form.Item>
        <Form.Item name="idDocType" label={tt('field.idDocType')}>
          <Select allowClear options={ID_DOC_TYPES.map((x) => ({ value: x, label: tt(`idDocType.${x}`) }))} />
        </Form.Item>
        <Form.Item name="nationalId" label={tt('field.idNumber')} extra={payee?.nationalIdLast4 ? `${keep} (…${payee.nationalIdLast4})` : keep}>
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item name="taxCode" label={tt('field.taxCode')} extra={payee?.taxCodeLast4 ? `${keep} (…${payee.taxCodeLast4})` : keep}>
          <Input autoComplete="off" />
        </Form.Item>
        <Form.Item name="residency" label={tt('field.residency')}>
          <Select options={RESIDENCIES.map((r) => ({ value: r, label: tt(`residency.${r}`) }))} />
        </Form.Item>
        <Form.Item name="address" label={tt('field.address')}>
          <Input />
        </Form.Item>
        <Form.Item name="email" label={t('field.email', { defaultValue: 'Email' })} rules={[{ type: 'email' }]}>
          <Input />
        </Form.Item>
        <Form.Item name="bankCode" label={tt('field.bankCode')}>
          <Input />
        </Form.Item>
        <Form.Item name="accountNo" label={tt('field.accountNo')} extra={payee?.accountNoLast4 ? `${keep} (…${payee.accountNoLast4})` : keep}>
          <Input autoComplete="off" />
        </Form.Item>
        {payee ? (
          <Form.Item name="status" label={t('field.status')}>
            <Select
              options={['ACTIVE', 'INACTIVE'].map((s) => ({ value: s, label: tt(`status.${s}`) }))}
            />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

interface PaymentValues {
  casualPayeeId: UUID;
  legalEntityId: UUID;
  paymentDate: Dayjs;
  contractRef?: string;
  description?: string;
  grossAmount: number;
}

/** Creates or edits (while DRAFT) a casual payment; PIT is withheld by the backend's rules. */
export function PaymentDrawer({ payment, legalEntityId, onClose }: { payment?: CasualPayment | null; legalEntityId?: UUID; onClose: () => void }) {
  const { t: tt } = useTranslation(PIT_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<PaymentValues>();
  const m = usePitMutation((v: PaymentValues) => {
    const body = {
      casualPayeeId: v.casualPayeeId,
      legalEntityId: v.legalEntityId,
      paymentDate: iso(v.paymentDate) as string,
      contractRef: clean(v.contractRef),
      description: clean(v.description),
      grossAmount: v.grossAmount,
      costCentreId: null,
      version: payment?.version ?? null,
    };
    return payment ? casualApi.updatePayment(payment.id, body) : casualApi.createPayment(body);
  });
  const submit = async () => {
    let v: PaymentValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await m.mutateAsync(v);
      if (payment) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown
    }
  };
  return (
    <FormDrawer open onClose={onClose} title={payment ? tt('casual.editPayment') : tt('casual.newPayment')} onSubmit={() => void submit()} submitting={m.isPending} error={m.error}>
      <Form<PaymentValues>
        form={form}
        layout="vertical"
        initialValues={
          payment
            ? {
                casualPayeeId: payment.casualPayeeId,
                legalEntityId: payment.legalEntityId,
                paymentDate: dayjs(payment.paymentDate),
                contractRef: payment.contractRef ?? undefined,
                description: payment.description ?? undefined,
                grossAmount: payment.grossAmount,
              }
            : { legalEntityId, paymentDate: dayjs() }
        }
      >
        <Form.Item name="casualPayeeId" label={tt('field.payee')} rules={[{ required: true, message: tt('field.payeeRequired') }]}>
          <CasualPayeeSelect />
        </Form.Item>
        <Form.Item name="legalEntityId" label={tt('field.legalEntity')} rules={[{ required: true, message: tt('field.legalEntityRequired') }]}>
          <LegalEntitySelect />
        </Form.Item>
        <Form.Item name="paymentDate" label={tt('field.paymentDate')} rules={[{ required: true, message: tt('casual.dateRequired') }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="contractRef" label={tt('field.contractRef')}>
          <Input />
        </Form.Item>
        <Form.Item name="description" label={tt('field.description')}>
          <Input.TextArea rows={2} />
        </Form.Item>
        <Form.Item name="grossAmount" label={tt('field.gross')} rules={[{ required: true, message: tt('casual.grossRequired') }]}>
          <MoneyInput />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
