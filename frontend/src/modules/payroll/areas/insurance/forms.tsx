import { Alert, Form, Input, Modal, Select } from 'antd';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { clean } from '../../common';
import { SI_FORMS, SI_STATUSES, type SiMonth } from './api';
import { useAdjustSi, useGenerateSiDeclaration } from './queries';
import { monthLabel } from './components';
import { INSURANCE_NS } from './i18n';

interface AdjustValues {
  status: string;
  exemptionReasonCode?: string;
  basisAmount: number;
  eeAmount?: number | null;
  erAmount?: number | null;
}

/** A manual correction of a month's current row (US-PAY-064): the row is superseded by an ADJUSTMENT row. */
export function AdjustModal({ row, onClose }: { row: SiMonth; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INSURANCE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AdjustValues>();
  const adjust = useAdjustSi();
  const status = Form.useWatch('status', form) ?? row.status;
  const contributes = status === 'CONTRIBUTE';

  const submit = async () => {
    let v: AdjustValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await adjust.mutateAsync({
        id: row.id,
        body: {
          status: v.status,
          exemptionReasonCode: contributes ? null : clean(v.exemptionReasonCode),
          basisAmount: v.basisAmount,
          eeAmount: contributes ? (v.eeAmount ?? null) : null,
          erAmount: contributes ? (v.erAmount ?? null) : null,
          version: row.version,
        },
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
      title={ti('adjust.title', { month: monthLabel(row.contributionMonth), type: ti(`siType.${row.insuranceType}`, { defaultValue: row.insuranceType }) })}
      okText={t('action.save')}
      cancelText={t('action.cancel')}
      onOk={() => void submit()}
      confirmLoading={adjust.isPending}
      onCancel={onClose}
    >
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={ti('adjust.hint')} />
      {adjust.error ? <ProblemAlert error={adjust.error} style={{ marginBottom: 12 }} /> : null}
      <Form<AdjustValues>
        form={form}
        layout="vertical"
        initialValues={{ status: row.status, exemptionReasonCode: row.exemptionReasonCode ?? undefined, basisAmount: row.basisAmount }}
      >
        <Form.Item name="status" label={t('field.status')}>
          <Select options={SI_STATUSES.map((s) => ({ value: s, label: ti(`siStatus.${s}`) }))} />
        </Form.Item>
        {!contributes ? (
          <Form.Item name="exemptionReasonCode" label={ti('field.exemptionReason')}>
            <Input />
          </Form.Item>
        ) : null}
        <Form.Item name="basisAmount" label={ti('field.basis')} rules={[{ required: true, message: ti('adjust.basisRequired') }]}>
          <MoneyInput />
        </Form.Item>
        {contributes ? (
          <>
            <Form.Item name="eeAmount" label={ti('field.employee')} extra={ti('adjust.amountHint')}>
              <MoneyInput />
            </Form.Item>
            <Form.Item name="erAmount" label={ti('field.employer')} extra={ti('adjust.amountHint')}>
              <MoneyInput />
            </Form.Item>
          </>
        ) : null}
      </Form>
    </Modal>
  );
}

/** Generates (or regenerates, until exported) a VSS declaration of the month (BR-PAY-047). */
export function GenerateModal({ legalEntityId, month, onClose }: { legalEntityId: UUID; month: string; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ti } = useTranslation(INSURANCE_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ formCode: string }>();
  const generate = useGenerateSiDeclaration();

  const submit = async () => {
    const v = await form.validateFields();
    try {
      await generate.mutateAsync({ legalEntityId, month, formCode: v.formCode });
      fb.done(ti('declarations.generated'));
      onClose();
    } catch {
      // shown in the modal
    }
  };

  return (
    <Modal
      open
      title={ti('declarations.generateTitle', { month: monthLabel(month) })}
      okText={ti('declarations.generate')}
      cancelText={t('action.cancel')}
      onOk={() => void submit()}
      confirmLoading={generate.isPending}
      onCancel={onClose}
    >
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={ti('declarations.generateHint')} />
      {generate.error ? <ProblemAlert error={generate.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ formCode: 'D02_LT' }}>
        <Form.Item name="formCode" label={ti('field.form')}>
          <Select options={SI_FORMS.map((f) => ({ value: f, label: ti(`form.${f}`) }))} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
