import { Alert, Col, DatePicker, Form, Input, Row, Select, Table, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatMoney } from '@/shared/format';
import { clean, iso, PAY_NS, PayerAccountSelect, type RunLookup } from '../../common';
import { ENCODINGS, FILE_FORMATS, TRANSFER_SCOPES, type BankFileTemplate, type Generation } from './api';
import { useBankTemplates, useGenerateBankFiles, useSaveTemplate } from './queries';
import { BANK_NS } from './i18n';

/** A starting layout for a new CSV template (see `BankFileLayout`). */
export const SAMPLE_LAYOUT = {
  diacritics: false,
  columnHeader: true,
  delimiter: ',',
  dateFormat: 'dd/MM/yyyy',
  amountScale: 0,
  detail: [
    { name: 'STT', source: 'LINE_NO' },
    { name: 'So tai khoan', source: 'ACCOUNT_NO' },
    { name: 'Ten nguoi nhan', source: 'PAYEE_NAME' },
    { name: 'Ma ngan hang', source: 'BANK_CODE' },
    { name: 'So tien', source: 'AMOUNT' },
    { name: 'Noi dung', source: 'DESCRIPTION' },
  ],
};

interface TemplateValues {
  code: string;
  bankCode: string;
  name: string;
  fileFormat: string;
  transferScope: string;
  encoding?: string;
  layout: string;
}

const CODE = /^[A-Z][A-Z0-9_]{1,39}$/;

/** Creates a template, or a new version of `base` (same code; the base stays until deactivated). */
export function TemplateDrawer({ base, onClose }: { base?: BankFileTemplate; onClose: () => void }) {
  const { t } = useTranslation(BANK_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<TemplateValues>();
  const save = useSaveTemplate();

  const submit = async () => {
    let v: TemplateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        baseId: base?.id,
        body: {
          code: base ? base.code : v.code.trim().toUpperCase(),
          bankCode: v.bankCode.trim().toUpperCase(),
          name: v.name.trim(),
          fileFormat: v.fileFormat,
          transferScope: v.transferScope,
          encoding: clean(v.encoding),
          layout: JSON.parse(v.layout) as Record<string, unknown>,
        },
      });
      fb.created();
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer
      open
      width={760}
      onClose={onClose}
      title={base ? t('template.newVersionTitle', { code: base.code, no: base.templateVersion + 1 }) : t('template.createTitle')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<TemplateValues>
        form={form}
        layout="vertical"
        initialValues={
          base
            ? {
                code: base.code,
                bankCode: base.bankCode,
                name: base.name,
                fileFormat: base.fileFormat,
                transferScope: base.transferScope,
                encoding: base.encoding ?? undefined,
                layout: JSON.stringify(base.layout, null, 2),
              }
            : { fileFormat: 'CSV', transferScope: 'BOTH', encoding: 'UTF-8', layout: JSON.stringify(SAMPLE_LAYOUT, null, 2) }
        }
      >
        <Row gutter={16}>
          <Col xs={24} md={8}>
            <Form.Item
              name="code"
              label={t('field.code')}
              rules={[
                { required: true, message: tp('common.codeRequired') },
                { validator: (_, v: string) => (!v || CODE.test(v.trim().toUpperCase()) ? Promise.resolve() : Promise.reject(new Error(tp('common.codeInvalid')))) },
              ]}
            >
              <Input disabled={!!base} />
            </Form.Item>
          </Col>
          <Col xs={24} md={6}>
            <Form.Item name="bankCode" label={t('field.bankCode')} rules={[{ required: true, whitespace: true, message: t('template.bankCodeRequired') }]}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={10}>
            <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }]}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="fileFormat" label={t('field.fileFormat')} rules={[{ required: true }]}>
              <Select options={FILE_FORMATS.map((f) => ({ value: f, label: t(`fileFormat.${f}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="transferScope" label={t('field.transferScope')} rules={[{ required: true }]}>
              <Select options={TRANSFER_SCOPES.map((s) => ({ value: s, label: t(`scope.${s}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="encoding" label={t('field.encoding')}>
              <Select allowClear options={ENCODINGS.map((e) => ({ value: e, label: e }))} />
            </Form.Item>
          </Col>
        </Row>
        <Form.Item
          name="layout"
          label={t('field.layout')}
          extra={t('template.layoutHint')}
          rules={[
            {
              validator: (_, v: string) => {
                try {
                  const parsed = JSON.parse(v ?? '') as unknown;
                  const ok = !!parsed && typeof parsed === 'object' && !Array.isArray(parsed) && Array.isArray((parsed as { detail?: unknown }).detail);
                  return ok ? Promise.resolve() : Promise.reject(new Error(t('template.layoutDetail')));
                } catch {
                  return Promise.reject(new Error(t('template.layoutJson')));
                }
              },
            },
          ]}
        >
          <Input.TextArea rows={16} spellCheck={false} style={{ fontFamily: 'monospace', fontSize: 12 }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

interface GenerateValues {
  templateId: UUID;
  interbankTemplateId?: UUID;
  payerBankAccountId?: UUID;
  paymentDate?: Dayjs;
  reason?: string;
}

/**
 * Generates the payment files of a run (regenerating cancels the files not yet sent and needs a reason, BR-PAY-112).
 */
export function GenerateDrawer({
  run,
  reasonRequired = false,
  onClose,
  onDone,
}: {
  run: RunLookup;
  reasonRequired?: boolean;
  onClose: () => void;
  onDone: (g: Generation) => void;
}) {
  const { t } = useTranslation(BANK_NS);
  const [form] = Form.useForm<GenerateValues>();
  const templates = useBankTemplates({ status: 'ACTIVE' });
  const generate = useGenerateBankFiles();
  const options = (templates.data ?? []).map((x) => ({
    value: x.id,
    label: `${x.code} v${x.templateVersion} · ${x.bankCode} · ${t(`scope.${x.transferScope}`)}`,
    scope: x.transferScope,
  }));

  const submit = async () => {
    let v: GenerateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const g = await generate.mutateAsync({
        runId: run.id,
        body: {
          templateId: v.templateId,
          interbankTemplateId: v.interbankTemplateId ?? null,
          payerBankAccountId: v.payerBankAccountId ?? null,
          paymentDate: iso(v.paymentDate),
          reason: v.reason?.trim() || null,
        },
      });
      onDone(g);
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={t('generate.title', { no: run.runNo })}
      submitLabel={t('generate.submit')}
      onSubmit={() => void submit()}
      submitting={generate.isPending}
      error={generate.error}
    >
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('generate.hint')} />
      <Form<GenerateValues> form={form} layout="vertical" initialValues={{ paymentDate: run.paymentDate ? dayjs(run.paymentDate) : undefined }}>
        <Form.Item name="templateId" label={t('field.template')} rules={[{ required: true, message: t('generate.templateRequired') }]}>
          <Select loading={templates.isLoading} options={options} showSearch optionFilterProp="label" />
        </Form.Item>
        <Form.Item name="interbankTemplateId" label={t('field.interbankTemplate')} extra={t('generate.interbankHint')}>
          <Select allowClear options={options.filter((o) => o.scope !== 'SAME_BANK')} showSearch optionFilterProp="label" />
        </Form.Item>
        <Form.Item name="payerBankAccountId" label={t('field.payerAccount')} extra={t('generate.payerHint')}>
          <PayerAccountSelect legalEntityId={run.legalEntityId} />
        </Form.Item>
        <Form.Item name="paymentDate" label={t('field.paymentDate')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        {reasonRequired ? (
          <Form.Item name="reason" label={t('field.regenerationReason')} rules={[{ required: true, whitespace: true, message: t('generate.reasonRequired') }]}>
            <Input.TextArea rows={2} maxLength={500} />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

/** Payees that could not be paid by transfer, after a generation. */
export function MissingPayees({ generation }: { generation: Generation }) {
  const { t } = useTranslation(BANK_NS);
  const cash = generation.cash ?? [];
  if (generation.missing.length === 0 && generation.skipped === 0 && cash.length === 0) return null;
  if (generation.missing.length === 0 && generation.skipped === 0) {
    return (
      <Alert
        type="info"
        showIcon
        style={{ marginBottom: 16 }}
        message={t('generate.cashTitle', { count: cash.length, total: formatMoney(cash.reduce((s, c) => s + c.amount, 0)) })}
      />
    );
  }
  return (
    <Alert
      type="warning"
      showIcon
      style={{ marginBottom: 16 }}
      message={t('generate.missingTitle', { count: generation.missing.length, skipped: generation.skipped })}
      description={
        generation.missing.length > 0 ? (
          <Table
            size="small"
            rowKey="employmentId"
            pagination={false}
            dataSource={generation.missing}
            columns={[
              { title: t('field.employeeNo'), dataIndex: 'employeeNo' },
              { title: t('field.payeeName'), dataIndex: 'fullName' },
              { title: t('field.amount'), dataIndex: 'net', align: 'right', render: (v: number) => formatMoney(v) },
              { title: t('field.reason'), dataIndex: 'reason', render: (r: string) => <Typography.Text>{t(`missing.${r}`, { defaultValue: r })}</Typography.Text> },
            ]}
          />
        ) : undefined
      }
    />
  );
}
