import { useEffect, useMemo, useState, type ReactNode } from 'react';
import { Alert, Button, Card, Checkbox, Col, DatePicker, Divider, Form, Input, InputNumber, Radio, Row, Select, Space, Tag, Upload } from 'antd';
import { FileTextOutlined, UploadOutlined } from '@ant-design/icons';
import type { UploadFile } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { usePermission } from '@/shared/auth';
import { DescriptionList, FormDrawer, MoneyInput, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatDateTime, formatMoney, today } from '@/shared/format';
import {
  applyFieldErrors,
  blankToNull,
  fromIsoDate,
  JobTitleSelect,
  LocationSelect,
  OrgUnitSelect,
  toIsoDate,
} from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import { LegalBasisFormItem } from './legalBasis';
import {
  APPENDIX_CHANGE_KEYS,
  APPENDIX_PAY_KEYS,
  CONTRACT_TYPES,
  DECISION_TYPES,
  FLOW_ONLY_DECISION_TYPES,
  documentLinkApi,
  END_DATE_REQUIRED,
  PROBATION_CLAUSE_ALLOWED,
  PROBATION_LEVELS,
  signForm,
  SUSPENSION_REASONS,
  type AppendixChangeKey,
  type ContractTypeCode,
  type ContractView,
  type DecisionType,
  type LabourTerms,
  type IssueDecisionRequest,
  type ProbationResultRequest,
  type ReissueDecisionRequest,
  type SuspensionReason,
  type SuspensionRequest,
  type TermsRequest,
} from './api';
import { useProbationDraft } from './queries';
import './i18n';

export const NS = 'people-contracts';

/** Status tag with this area's labels (contracts, appendices, suspensions, decisions share one map). */
export function AreaStatusTag({ status }: { status: string | null | undefined }) {
  const { t } = useTranslation(NS);
  const labels = useMemo(
    () =>
      Object.fromEntries(
        ['DRAFT', 'PENDING_SIGNATURE', 'ACTIVE', 'SUSPENDED', 'EXPIRED', 'TERMINATED', 'SUPERSEDED', 'CANCELLED', 'SIGNED', 'APPROVED', 'ENDED', 'PENDING_APPROVAL'].map(
          (s) => [s, t(`status.${s}`)],
        ),
      ),
    [t],
  );
  return <StatusTag status={status} labels={labels} />;
}

/** Legal exceptions to the two-definite-contract rule (`contract.definite.consecutive_exceptions`, BR-PPL-053). */
export const DEFINITE_EXCEPTIONS = ['ELDERLY_WORKER', 'FOREIGN_WORKER', 'SOE_MANAGER', 'UNION_OFFICER_TERM'] as const;

export function ContractTypeLabel({ code }: { code: string | null | undefined }) {
  const { t } = useTranslation(NS);
  return <>{code ? t(`type.${code}`, { defaultValue: code }) : '—'}</>;
}

/** "01/01/2026 – 31/12/2026" or "01/01/2026 –" (end inclusive). */
export function formatTerm(start: ISODate | null | undefined, end: ISODate | null | undefined): string {
  return `${formatDate(start)} – ${end ? formatDate(end) : ''}`.trim();
}

/** Opens a Core document through a short-lived signed URL (never stored). */
export function DocumentLinkButton({ documentId, size = 'small' }: { documentId: UUID | null | undefined; size?: 'small' | 'middle' }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [loading, setLoading] = useState(false);
  if (!documentId) return null;
  const open = async () => {
    setLoading(true);
    try {
      const link = await documentLinkApi.downloadLink(documentId);
      window.open(link.url, '_blank', 'noopener');
    } catch (e) {
      fb.failed(e);
    } finally {
      setLoading(false);
    }
  };
  return (
    <Button size={size} icon={<FileTextOutlined />} loading={loading} onClick={() => void open()}>
      {t('contracts.open')}
    </Button>
  );
}

// ------------------------------------------------------------------------------------------------ sign

/**
 * Paper signature (R2-10: no e-sign in P1): signed scan + (optionally) the sign date, sent multipart with the record
 * version. Used for contracts and decisions (`withSignDate`) and appendices (scan only).
 */
export function SignDrawer({
  open,
  title,
  version,
  withSignDate,
  onClose,
  submit,
  pending,
  error,
  successText,
}: {
  open: boolean;
  title: string;
  version: number;
  withSignDate: boolean;
  onClose: () => void;
  submit: (form: FormData) => Promise<unknown>;
  pending: boolean;
  error: unknown;
  successText: string;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ signDate?: Dayjs | null; file?: UploadFile[] }>();

  useEffect(() => {
    if (open) form.resetFields();
  }, [open, form]);

  const onSubmit = async () => {
    let values;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    const file = values.file?.[0]?.originFileObj as File | undefined;
    if (!file) return;
    try {
      await submit(signForm(file, version, withSignDate ? toIsoDate(values.signDate) : null));
      fb.done(successText);
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={title} onSubmit={() => void onSubmit()} submitting={pending} error={error} width={480}>
      <Form form={form} layout="vertical" initialValues={{ signDate: fromIsoDate(today()) }}>
        {withSignDate ? (
          <Form.Item name="signDate" label={t('field.signDate')} rules={[{ required: true, message: t('field.signDate') }]}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        <Form.Item
          name="file"
          label={t('field.file')}
          valuePropName="fileList"
          getValueFromEvent={(e: { fileList: UploadFile[] }) => e.fileList.slice(-1)}
          rules={[{ required: true, type: 'array', min: 1, message: t('field.fileRequired') }]}
        >
          <Upload beforeUpload={() => false} maxCount={1} accept=".pdf,.jpg,.jpeg,.png">
            <Button icon={<UploadOutlined />}>{t('field.file')}</Button>
          </Upload>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ terms

interface TermsValues {
  contractTypeCode?: ContractTypeCode;
  startDate?: Dayjs | null;
  endDate?: Dayjs | null;
  probationDays?: number | null;
  probationLevelCode?: string;
  probationPayPct?: number | null;
  signatoryName?: string;
  signatoryTitle?: string;
  jobTitleId?: UUID | null;
  definiteExceptionCode?: string;
  definiteExceptionNote?: string;
  signatoryAuthorisationNo?: string;
  signatoryAuthorisationDate?: Dayjs | null;
  labourTerms?: LabourTermsValues;
}

/** Labour Code art. 21 terms in the form (BR-PPL-057). */
interface LabourTermsValues {
  workplace?: string;
  workingTime?: string;
  payBasis?: 'GROSS' | 'NET';
  salaryAmount?: number | null;
  paymentMethod?: string;
  paymentTiming?: string;
  allowances?: { name?: string; amount?: number | null }[];
  socialInsurance?: string;
  employeeAddress?: string;
}

function labourTermsToRequest(v: LabourTermsValues | undefined): TermsRequest['labourTerms'] {
  if (!v) return null;
  const { allowances, ...rest } = v;
  const rows = (allowances ?? []).filter((a) => a?.name?.trim()).map((a) => ({ name: a.name!.trim(), amount: a.amount ?? null }));
  const out = { ...blankToNull(rest as Record<string, unknown>), allowances: rows.length ? rows : null } as NonNullable<TermsRequest['labourTerms']>;
  return Object.values(out).some((x) => x !== null && x !== undefined) ? out : null;
}

function labourTermsValues(t: LabourTerms | null | undefined): LabourTermsValues {
  return {
    workplace: t?.workplace ?? undefined,
    workingTime: t?.workingTime ?? undefined,
    payBasis: t?.payBasis ?? undefined,
    salaryAmount: t?.salaryAmount ?? null,
    paymentMethod: t?.paymentMethod ?? undefined,
    paymentTiming: t?.paymentTiming ?? undefined,
    allowances: t?.allowances?.map((a) => ({ name: a.name, amount: a.amount ?? null })) ?? [],
    socialInsurance: t?.socialInsurance ?? undefined,
    employeeAddress: t?.employeeAddress ?? undefined,
  };
}

export function termsToRequest(v: TermsValues): TermsRequest {
  const { startDate, endDate, signatoryAuthorisationDate, labourTerms, ...rest } = v;
  const type = v.contractTypeCode;
  return {
    ...blankToNull(rest as Record<string, unknown>),
    signatoryAuthorisationDate: toIsoDate(signatoryAuthorisationDate),
    labourTerms: labourTermsToRequest(labourTerms),
    contractTypeCode: type ?? null,
    startDate: toIsoDate(startDate),
    endDate: type === 'INDEFINITE' ? null : toIsoDate(endDate),
    probationDays: type === 'PROBATION' || (type && PROBATION_CLAUSE_ALLOWED.includes(type)) ? (v.probationDays ?? null) : null,
  } as TermsRequest;
}

/** "2 tháng 15 ngày": length of an inclusive term, for the hint under the end date. */
function termLength(start: Dayjs | null | undefined, end: Dayjs | null | undefined, t: (k: string, o?: Record<string, unknown>) => string): string | null {
  if (!start || !end || end.isBefore(start, 'day')) return null;
  const after = end.add(1, 'day');
  const months = after.diff(start, 'month');
  const days = after.diff(start.add(months, 'month'), 'day');
  const parts = [months ? t('terms.months', { count: months }) : null, days ? t('terms.days', { count: days }) : null].filter(Boolean);
  return parts.length ? t('terms.length', { length: parts.join(' ') }) : null;
}

/**
 * The fields of a `TermsRequest`, for use inside a `Form`, grouped as term / probation / signing. `prefix` nests them
 * (e.g. `['nextContract']` in the probation drawer). Probation levels are the keys of the legal parameter
 * `contract.probation.max_days`; two-definite exceptions come from the legal pack (no list API), so they stay free-text
 * codes validated by the backend.
 */
export function TermsFields({ prefix = [], allowedTypes = CONTRACT_TYPES }: { prefix?: string[]; allowedTypes?: ContractTypeCode[] }) {
  const { t } = useTranslation(NS);
  const form = Form.useFormInstance();
  const name = (n: string) => [...prefix, n];
  const type = Form.useWatch(name('contractTypeCode'), form) as ContractTypeCode | undefined;
  const start = Form.useWatch(name('startDate'), form) as Dayjs | null | undefined;
  const end = Form.useWatch(name('endDate'), form) as Dayjs | null | undefined;
  const days = Form.useWatch(name('probationDays'), form) as number | null | undefined;
  const exceptionCode = Form.useWatch(name('definiteExceptionCode'), { form, preserve: true }) as string | undefined;
  const needsEnd = !!type && END_DATE_REQUIRED.includes(type);
  const agreement = type === 'PROBATION';
  const probation = agreement || (!!type && PROBATION_CLAUSE_ALLOWED.includes(type));
  const definite = type === 'DEFINITE' || type === 'SEASONAL';
  const canPay = usePermission(P.COMPENSATION_UPDATE);
  const [exceptionTicked, setExceptionTicked] = useState(false);
  const showException = exceptionTicked || !!exceptionCode;

  const probationEnd = agreement ? end : start && days ? start.add(days - 1, 'day') : null;

  return (
    <>
      <Divider orientation="left" orientationMargin={0} style={{ marginTop: 0 }}>
        {t('terms.sectionTerm')}
      </Divider>
      <Form.Item name={name('contractTypeCode')} label={t('field.contractType')} rules={[{ required: true, message: t('contracts.typeRequired') }]}>
        <Select
          options={allowedTypes.map((c) => ({ value: c, label: t(`type.${c}`) }))}
          disabled={allowedTypes.length === 1}
          onChange={(v: ContractTypeCode) => {
            if (v === 'INDEFINITE') form.setFieldValue(name('endDate'), null);
          }}
        />
      </Form.Item>
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name={name('startDate')} label={t('field.startDate')} rules={[{ required: true, message: t('contracts.startRequired') }]}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item
            name={name('endDate')}
            label={t('field.endDate')}
            dependencies={[name('startDate')]}
            extra={type === 'INDEFINITE' ? t('terms.noEnd') : termLength(start, end, (k, o) => String(t(k, o ?? {})))}
            rules={[
              { required: needsEnd, message: t('contracts.endRequired') },
              ({ getFieldValue }) => ({
                validator: (_, v: Dayjs | null | undefined) => {
                  const s = getFieldValue(name('startDate')) as Dayjs | null | undefined;
                  return v && s && v.isBefore(s, 'day') ? Promise.reject(new Error(t('terms.endBeforeStart'))) : Promise.resolve();
                },
              }),
            ]}
          >
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} disabled={type === 'INDEFINITE'} />
          </Form.Item>
        </Col>
      </Row>
      <Form.Item name={name('jobTitleId')} label={t('field.jobTitle')} extra={t('terms.jobTitleHint')}>
        <JobTitleSelect />
      </Form.Item>

      {probation ? (
        <>
          <Divider orientation="left" orientationMargin={0}>
            {t('contracts.probation')}
          </Divider>
          <Form.Item name={name('probationLevelCode')} label={t('field.probationLevel')} tooltip={t('field.probationLevelHint')}>
            <Select allowClear placeholder={t('terms.levelFromGrade')} options={PROBATION_LEVELS.map((v) => ({ value: v, label: t(`probationLevel.${v}`) }))} />
          </Form.Item>
          <Row gutter={16}>
            <Col xs={24} sm={12}>
              <Form.Item
                name={name('probationDays')}
                label={t('field.probationDays')}
                extra={probationEnd ? `${t('field.probationEndDate')}: ${formatDate(toIsoDate(probationEnd))}` : undefined}
              >
                <InputNumber min={1} style={{ width: '100%' }} addonAfter={t('terms.dayUnit')} />
              </Form.Item>
            </Col>
            <Col xs={24} sm={12}>
              <Form.Item name={name('probationPayPct')} label={t('field.probationPayPct')}>
                <InputNumber min={0} max={100} style={{ width: '100%' }} addonAfter="%" />
              </Form.Item>
            </Col>
          </Row>
        </>
      ) : null}

      <Divider orientation="left" orientationMargin={0}>
        {t('labourTerms.section')}
      </Divider>
      <Form.Item name={[...prefix, 'labourTerms', 'workplace']} label={t('labourTerms.workplace')} extra={t('labourTerms.workplaceHint')} rules={[{ max: 500 }]}>
        <Input />
      </Form.Item>
      <Form.Item name={[...prefix, 'labourTerms', 'workingTime']} label={t('labourTerms.workingTime')} rules={[{ max: 1000 }]}>
        <Input.TextArea rows={2} />
      </Form.Item>
      {!canPay ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('labourTerms.payNeedsPermission')} /> : null}
      <Row gutter={16}>
        <Col xs={24} sm={8}>
          <Form.Item name={[...prefix, 'labourTerms', 'payBasis']} label={t('labourTerms.payBasis')}>
            <Select allowClear disabled={!canPay} options={(['GROSS', 'NET'] as const).map((v) => ({ value: v, label: t(`labourTerms.payBasisOption.${v}`) }))} />
          </Form.Item>
        </Col>
        <Col xs={24} sm={16}>
          <Form.Item name={[...prefix, 'labourTerms', 'salaryAmount']} label={t('labourTerms.salaryAmount')} extra={t('labourTerms.salaryHint')}>
            <MoneyInput disabled={!canPay} aria-label={t('labourTerms.salaryAmount')} />
          </Form.Item>
        </Col>
      </Row>
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name={[...prefix, 'labourTerms', 'paymentMethod']} label={t('labourTerms.paymentMethod')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item name={[...prefix, 'labourTerms', 'paymentTiming']} label={t('labourTerms.paymentTiming')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
        </Col>
      </Row>
      <Form.List name={[...prefix, 'labourTerms', 'allowances']}>
        {(fields, { add, remove }) => (
          <>
            {fields.map((f) => (
              <Row gutter={8} key={f.key}>
                <Col xs={24} sm={13}>
                  <Form.Item name={[f.name, 'name']} label={f.name === 0 ? t('labourTerms.allowanceName') : undefined} rules={[{ required: true, message: t('labourTerms.allowanceNameRequired') }, { max: 200 }]}>
                    <Input disabled={!canPay} />
                  </Form.Item>
                </Col>
                <Col xs={20} sm={9}>
                  <Form.Item name={[f.name, 'amount']} label={f.name === 0 ? t('labourTerms.allowanceAmount') : undefined}>
                    <MoneyInput disabled={!canPay} aria-label={t('labourTerms.allowanceAmount')} />
                  </Form.Item>
                </Col>
                <Col xs={4} sm={2}>
                  <Button type="text" danger disabled={!canPay} onClick={() => remove(f.name)} aria-label={t('labourTerms.removeAllowance')} style={{ marginTop: f.name === 0 ? 30 : 0 }}>
                    ×
                  </Button>
                </Col>
              </Row>
            ))}
            <Button type="dashed" disabled={!canPay} onClick={() => add({})} style={{ marginBottom: 16 }}>
              {t('labourTerms.addAllowance')}
            </Button>
          </>
        )}
      </Form.List>
      <Form.Item name={[...prefix, 'labourTerms', 'socialInsurance']} label={t('labourTerms.socialInsurance')} rules={[{ max: 1000 }]}>
        <Input.TextArea rows={2} />
      </Form.Item>
      <Form.Item name={[...prefix, 'labourTerms', 'employeeAddress']} label={t('labourTerms.employeeAddress')} extra={t('labourTerms.employeeAddressHint')} rules={[{ max: 500 }]}>
        <Input />
      </Form.Item>

      <Divider orientation="left" orientationMargin={0}>
        {t('terms.sectionSigning')}
      </Divider>
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name={name('signatoryName')} label={t('field.signatoryName')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item name={name('signatoryTitle')} label={t('field.signatoryTitle')} rules={[{ max: 200 }]}>
            <Input />
          </Form.Item>
        </Col>
      </Row>
      <Row gutter={16}>
        <Col xs={24} sm={12}>
          <Form.Item name={name('signatoryAuthorisationNo')} label={t('field.signatoryAuthorisationNo')} tooltip={t('field.signatoryAuthorisationHint')} rules={[{ max: 100 }]}>
            <Input />
          </Form.Item>
        </Col>
        <Col xs={24} sm={12}>
          <Form.Item
            name={name('signatoryAuthorisationDate')}
            label={t('field.signatoryAuthorisationDate')}
            dependencies={[name('signatoryAuthorisationNo')]}
            rules={[
              ({ getFieldValue }) => ({
                validator: (_, v: Dayjs | null | undefined) =>
                  v && !String(getFieldValue(name('signatoryAuthorisationNo')) ?? '').trim()
                    ? Promise.reject(new Error(t('field.signatoryAuthorisationNoRequired')))
                    : Promise.resolve(),
              }),
            ]}
          >
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        </Col>
      </Row>
      {definite ? (
        <>
          <Checkbox
            checked={showException}
            onChange={(e) => {
              setExceptionTicked(e.target.checked);
              if (!e.target.checked) {
                form.setFieldValue(name('definiteExceptionCode'), undefined);
                form.setFieldValue(name('definiteExceptionNote'), undefined);
              }
            }}
            style={{ marginBottom: 12 }}
          >
            {t('field.definiteException')}
          </Checkbox>
          {showException ? (
            <>
              <Form.Item name={name('definiteExceptionCode')} label={t('terms.exceptionCode')}>
                <Select allowClear options={DEFINITE_EXCEPTIONS.map((c) => ({ value: c, label: t(`definiteExceptions.${c}`) }))} />
              </Form.Item>
              <Form.Item name={name('definiteExceptionNote')} label={t('field.definiteExceptionNote')} rules={[{ max: 1000 }]}>
                <Input.TextArea rows={2} />
              </Form.Item>
            </>
          ) : null}
        </>
      ) : null}
    </>
  );
}

/** The terms of an existing (draft) contract, to edit them. */
export function editTerms(c: ContractView): TermsValues {
  return {
    contractTypeCode: c.contractTypeCode,
    startDate: fromIsoDate(c.startDate) ?? null,
    endDate: c.endDate ? (fromIsoDate(c.endDate) ?? null) : null,
    probationDays: c.probationDays ?? null,
    probationLevelCode: c.probationLevelCode ?? undefined,
    probationPayPct: c.probationPayPct ?? null,
    jobTitleId: c.jobTitleId ?? null,
    signatoryName: c.signatoryName ?? undefined,
    signatoryTitle: c.signatoryTitle ?? undefined,
    definiteExceptionCode: c.definiteExceptionCode ?? undefined,
    definiteExceptionNote: c.definiteExceptionNote ?? undefined,
    signatoryAuthorisationNo: c.signatoryAuthorisationNo ?? undefined,
    signatoryAuthorisationDate: c.signatoryAuthorisationDate ? (fromIsoDate(c.signatoryAuthorisationDate) ?? null) : null,
    labourTerms: labourTermsValues(c.terms),
  };
}

/** Note above the edit drawer: only a draft is editable; which definite contract this is (BR-PPL-053). */
export function EditTermsNotice({ contract: c }: { contract: ContractView }) {
  const { t } = useTranslation(NS);
  return (
    <Alert
      type="info"
      showIcon
      style={{ marginBottom: 16 }}
      message={t('terms.editHint')}
      description={c.definiteSeq ? t('terms.definiteSeq', { seq: c.definiteSeq }) : undefined}
    />
  );
}

/** Initial terms of a follow-up contract: starts the day after `previous` ends, same job title / signatory. */
export function followUpTerms(previous: ContractView | null | undefined, type?: ContractTypeCode): TermsValues {
  const start = previous?.endDate ? fromIsoDate(previous.endDate)?.add(1, 'day') : fromIsoDate(today());
  return {
    contractTypeCode: type,
    startDate: start ?? null,
    jobTitleId: previous?.jobTitleId ?? null,
    signatoryName: previous?.signatoryName ?? undefined,
    signatoryTitle: previous?.signatoryTitle ?? undefined,
    signatoryAuthorisationNo: previous?.signatoryAuthorisationNo ?? undefined,
    signatoryAuthorisationDate: previous?.signatoryAuthorisationDate ? (fromIsoDate(previous.signatoryAuthorisationDate) ?? null) : null,
    labourTerms: followUpLabourTerms(previous),
  };
}

/**
 * Art. 21 terms carried to a follow-up contract: what HR entered (not the values completed from master data at
 * signing, which are re-read when the new contract is signed); pay only when the user could see it.
 */
function followUpLabourTerms(previous: ContractView | null | undefined): LabourTermsValues | undefined {
  const t = previous?.terms;
  if (!t) return undefined;
  const filled = new Set(t.defaulted ?? []);
  const v = labourTermsValues(t);
  if (filled.has('workplace')) v.workplace = undefined;
  if (filled.has('employeeAddress')) v.employeeAddress = undefined;
  if (previous?.payTermsMasked || filled.has('salaryAmount')) {
    v.payBasis = undefined;
    v.salaryAmount = null;
    v.allowances = [];
  }
  return v;
}

/** Create / renew / convert drawer. */
export function TermsDrawer({
  open,
  title,
  initial,
  allowedTypes,
  notice,
  onClose,
  submit,
  pending,
  error,
}: {
  open: boolean;
  title: string;
  initial?: TermsValues;
  allowedTypes?: ContractTypeCode[];
  /** Shown above the fields (e.g. the draft-only note when editing). */
  notice?: ReactNode;
  onClose: () => void;
  submit: (body: TermsRequest) => Promise<unknown>;
  pending: boolean;
  error: unknown;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<TermsValues>();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    if (initial) form.setFieldsValue(initial);
    // eslint-disable-next-line react-hooks/exhaustive-deps -- reset only when the drawer opens (`initial` is rebuilt each render)
  }, [open, form]);

  const onSubmit = async () => {
    let values: TermsValues;
    try {
      values = await form.validateFields();
    } catch {
      return;
    }
    try {
      await submit(termsToRequest(values));
      fb.done(t('contracts.saved'));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={title} onSubmit={() => void onSubmit()} submitting={pending} error={error} width={640}>
      {notice}
      <Form<TermsValues> form={form} layout="vertical">
        <TermsFields allowedTypes={allowedTypes} />
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ probation

/**
 * The probation-result screen (BR-PPL-052, PPL-P2C-07): HR records PASS / FAIL on the contract, or – when a probation
 * appraisal was finalised – the result locked to its recommendation; an open probation appraisal blocks it. A PASS of
 * a probation agreement drafts the next labour contract from the prefilled terms (hire hand-off or tenant default);
 * after the probation end only a PASS with its reason is possible; nobody records their own probation.
 */
export function ProbationDrawer({
  open,
  contract,
  onClose,
  submit,
  pending,
  error,
}: {
  open: boolean;
  contract: ContractView;
  onClose: () => void;
  submit: (body: ProbationResultRequest & { appraisal?: { id: UUID; version: number } | null }) => Promise<{ decisionNo?: string | null }>;
  pending: boolean;
  error: unknown;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm();
  const draftQ = useProbationDraft(contract.id, open);
  const draft = draftQ.data;
  const chosen = Form.useWatch('result', form) as 'PASS' | 'FAIL' | undefined;
  const agreement = contract.contractTypeCode === 'PROBATION';
  const locked = draft?.mode === 'APPRAISAL' ? (draft.lockedResult ?? undefined) : undefined;
  const result = locked ?? chosen;
  const late = !!draft?.late;
  const blocked = !draft || draft.mode === 'BLOCKED' || draft.mode === 'RECORDED' || draft.mode === 'NONE' || draft.ownProbation;

  useEffect(() => {
    if (!open || !draft) return;
    form.resetFields();
    const next = draft.nextContract;
    form.setFieldsValue({
      result: locked ?? (late ? 'PASS' : undefined),
      resultDate: fromIsoDate(today()),
      signatoryName: contract.signatoryName ?? undefined,
      signatoryTitle: contract.signatoryTitle ?? undefined,
      nextContract: {
        ...followUpTerms(contract, next?.contractTypeCode ?? 'DEFINITE'),
        startDate: next?.startDate ? fromIsoDate(next.startDate) : (followUpTerms(contract).startDate ?? null),
        endDate: next?.endDate ? fromIsoDate(next.endDate) : null,
        jobTitleId: undefined,
      },
    });
  }, [open, draft, contract, form, locked, late]);

  const onSubmit = async () => {
    if (blocked || !draft) return;
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const r = (locked ?? v.result) as 'PASS' | 'FAIL';
    try {
      const recorded = await submit({
        result: r,
        resultDate: toIsoDate(v.resultDate),
        signatoryName: v.signatoryName || null,
        signatoryTitle: v.signatoryTitle || null,
        nextContract: agreement && r === 'PASS' && v.nextContract ? termsToRequest(v.nextContract) : null,
        endsOn: !agreement && r === 'PASS' && !late && v.endsOn ? toIsoDate(v.endsOn) : null,
        lateReason: late ? v.lateReason?.trim() || null : null,
        appraisal: draft.mode === 'APPRAISAL' && draft.appraisal ? { id: draft.appraisal.id, version: draft.appraisal.version } : null,
      });
      fb.done(recorded.decisionNo ? t('contracts.decisionIssued', { no: recorded.decisionNo }) : t('contracts.probationRecorded'));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('contracts.probationTitle')} onSubmit={() => void onSubmit()} submitting={pending} error={error ?? draftQ.error} width={640}>
      {draft?.ownProbation ? <Alert type="error" showIcon message={t('probation.own')} style={{ marginBottom: 12 }} /> : null}
      {draft?.mode === 'BLOCKED' ? (
        <Alert type="warning" showIcon message={t('probation.blocked')} style={{ marginBottom: 12 }} />
      ) : null}
      {draft?.mode === 'APPRAISAL' ? (
        <Alert type="info" showIcon message={t('probation.locked', { result: t(`probationResult.${draft.lockedResult ?? 'PASS'}`) })} style={{ marginBottom: 12 }} />
      ) : null}
      {late && draft?.mode !== 'RECORDED' ? <Alert type="warning" showIcon message={t('probation.late')} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" disabled={blocked}>
        <Form.Item name="result" label={t('field.probationResult')} rules={[{ required: !locked, message: t('field.probationResult') }]}>
          <Radio.Group
            optionType="button"
            buttonStyle="solid"
            disabled={!!locked}
            options={[
              { value: 'PASS', label: t('probationResult.PASS') },
              { value: 'FAIL', label: t('probationResult.FAIL'), disabled: late },
            ]}
          />
        </Form.Item>
        <Form.Item name="resultDate" label={t('field.probationResultDate')} extra={contract.probationEndDate ? `${t('field.probationEndDate')}: ${formatDate(contract.probationEndDate)}` : undefined}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        {late ? (
          <Form.Item name="lateReason" label={t('probation.lateReason')} rules={[{ required: true, whitespace: true, message: t('probation.lateReason') }, { max: 500 }]}>
            <Input.TextArea rows={2} maxLength={500} showCount />
          </Form.Item>
        ) : null}
        {!agreement && result === 'PASS' && !late ? (
          <Form.Item name="endsOn" label={t('field.probationEndsOn')} extra={t('contracts.probationEndsOnHint')}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        <Space.Compact block>
          <Form.Item name="signatoryName" label={t('field.signatoryName')} style={{ width: '50%' }}>
            <Input />
          </Form.Item>
          <Form.Item name="signatoryTitle" label={t('field.signatoryTitle')} style={{ width: '50%' }}>
            <Input />
          </Form.Item>
        </Space.Compact>
        {result === 'FAIL' ? <Alert type="info" showIcon message={t('probation.failHint')} style={{ marginBottom: 12 }} /> : null}
        {agreement && result === 'PASS' ? (
          <>
            <Divider orientation="left">{t('contracts.probationNextContract')}</Divider>
            <Alert
              type="info"
              showIcon
              message={t('contracts.probationNextHint')}
              description={draft?.nextContractSource ? t(`probation.source.${draft.nextContractSource}`) : undefined}
              style={{ marginBottom: 12 }}
            />
            <TermsFields prefix={['nextContract']} allowedTypes={['DEFINITE', 'INDEFINITE', 'SEASONAL']} />
          </>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ appendix

interface ChangeRow {
  key?: AppendixChangeKey;
  value?: unknown;
}

/** New appendix: effective date + one or more amended terms (never the contract term, BR-PPL-055). */
export function AppendixDrawer({
  open,
  contract,
  onClose,
  submit,
  pending,
  error,
}: {
  open: boolean;
  contract: ContractView;
  onClose: () => void;
  submit: (body: { effectiveDate: ISODate; changes: Record<string, unknown> }) => Promise<unknown>;
  pending: boolean;
  error: unknown;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const canPay = usePermission(P.COMPENSATION_UPDATE);
  const [form] = Form.useForm<{ effectiveDate?: Dayjs | null; changes?: ChangeRow[] }>();
  const rows = (Form.useWatch('changes', form) ?? []) as ChangeRow[];
  const keys = APPENDIX_CHANGE_KEYS.filter((k) => canPay || !APPENDIX_PAY_KEYS.includes(k));

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    form.setFieldsValue({ effectiveDate: fromIsoDate(today()), changes: [{}] });
  }, [open, form]);

  const onSubmit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const changes: Record<string, unknown> = {};
    for (const r of v.changes ?? []) if (r.key && r.value !== undefined && r.value !== null && r.value !== '') changes[r.key] = r.value;
    if (Object.keys(changes).length === 0) {
      form.setFields([{ name: 'changes', errors: [t('appendices.changesRequired')] }]);
      return;
    }
    try {
      await submit({ effectiveDate: toIsoDate(v.effectiveDate) as ISODate, changes });
      fb.done(t('appendices.created'));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('appendices.create')} onSubmit={() => void onSubmit()} submitting={pending} error={error} width={640}>
      <Alert type="info" showIcon message={t('appendices.termHint')} style={{ marginBottom: 12 }} />
      <Form form={form} layout="vertical">
        <Form.Item
          name="effectiveDate"
          label={t('field.effectiveDate')}
          extra={formatTerm(contract.startDate, contract.endDate)}
          rules={[{ required: true, message: t('field.effectiveDate') }]}
        >
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.List name="changes">
          {(fields, { add, remove }, { errors }) => (
            <>
              {fields.map((f, i) => {
                const k = rows[i]?.key;
                const used = rows.map((r) => r?.key).filter((x, j) => x && j !== i);
                return (
                  <Space key={f.key} align="start" style={{ display: 'flex' }} wrap>
                    <Form.Item name={[f.name, 'key']} rules={[{ required: true, message: t('field.changes') }]} style={{ width: 200 }}>
                      <Select
                        aria-label={t('field.changes')}
                        placeholder={t('field.changes')}
                        options={keys.filter((x) => !used.includes(x)).map((x) => ({ value: x, label: t(`changeKey.${x}`) }))}
                        onChange={() => form.setFieldValue(['changes', f.name, 'value'], undefined)}
                      />
                    </Form.Item>
                    <Form.Item name={[f.name, 'value']} rules={[{ required: true, message: t('field.changes') }]} style={{ width: 300 }}>
                      {changeInput(k, t(`changeKey.${k ?? 'other'}`))}
                    </Form.Item>
                    <Button type="link" danger onClick={() => remove(f.name)} disabled={fields.length === 1}>
                      ✕
                    </Button>
                  </Space>
                );
              })}
              <Form.ErrorList errors={errors} />
              <Button onClick={() => add({})} disabled={fields.length >= keys.length}>
                {t('appendices.addChange')}
              </Button>
              {!canPay ? <div style={{ marginTop: 8, color: 'rgba(0,0,0,0.45)' }}>{t('appendices.payNeedsPermission')}</div> : null}
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

function changeInput(key: AppendixChangeKey | undefined, label: string) {
  switch (key) {
    case 'salary':
      return <MoneyInput aria-label={label} style={{ width: '100%' }} />;
    case 'jobTitleId':
      return <JobTitleSelect aria-label={label} />;
    case 'orgUnitId':
      return <OrgUnitSelect aria-label={label} />;
    case 'locationId':
      return <LocationSelect aria-label={label} />;
    case 'workingTime':
    case 'other':
    case 'allowances':
      return <Input.TextArea aria-label={label} rows={1} autoSize />;
    default:
      return <Input aria-label={label} />;
  }
}

/** Renders an appendix's `changes` map with this area's term labels. */
export function ChangesList({ changes, masked }: { changes: Record<string, unknown>; masked: boolean }) {
  const { t } = useTranslation(NS);
  return (
    <Space direction="vertical" size={0}>
      {Object.entries(changes).map(([k, v]) => (
        <span key={k}>
          <b>{t(`changeKey.${k}`, { defaultValue: k })}:</b> {String(v)}
        </span>
      ))}
      {masked ? <i>{t('appendices.masked')}</i> : null}
    </Space>
  );
}

// ------------------------------------------------------------------------------------------------ suspension

export function SuspensionDrawer({
  open,
  contract,
  onClose,
  submit,
  pending,
  error,
}: {
  open: boolean;
  contract: ContractView;
  onClose: () => void;
  submit: (body: SuspensionRequest) => Promise<unknown>;
  pending: boolean;
  error: unknown;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    form.setFieldsValue({ signatoryName: contract.signatoryName ?? undefined, signatoryTitle: contract.signatoryTitle ?? undefined });
  }, [open, contract, form]);

  const onSubmit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await submit({
        reasonCode: v.reasonCode as SuspensionReason,
        validFrom: toIsoDate(v.validFrom) as ISODate,
        plannedEndDate: toIsoDate(v.plannedEndDate),
        signatoryName: v.signatoryName || null,
        signatoryTitle: v.signatoryTitle || null,
      });
      fb.done(t('suspensions.created'));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('suspensions.create')} onSubmit={() => void onSubmit()} submitting={pending} error={error} width={520}>
      <Form form={form} layout="vertical">
        <Form.Item name="reasonCode" label={t('field.reason')} rules={[{ required: true, message: t('field.reason') }]}>
          <Select options={SUSPENSION_REASONS.map((r) => ({ value: r, label: t(`suspensionReason.${r}`) }))} />
        </Form.Item>
        <Space.Compact block>
          <Form.Item name="validFrom" label={t('field.validFrom')} style={{ width: '50%' }} rules={[{ required: true, message: t('field.validFrom') }]}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
          <Form.Item name="plannedEndDate" label={t('field.plannedEndDate')} style={{ width: '50%' }}>
            <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
          </Form.Item>
        </Space.Compact>
        <Space.Compact block>
          <Form.Item name="signatoryName" label={t('field.signatoryName')} style={{ width: '50%' }}>
            <Input />
          </Form.Item>
          <Form.Item name="signatoryTitle" label={t('field.signatoryTitle')} style={{ width: '50%' }}>
            <Input />
          </Form.Item>
        </Space.Compact>
      </Form>
    </FormDrawer>
  );
}

/** One-date drawer (return to work, notice date…). */
export function DateDrawer({
  open,
  title,
  label,
  required = true,
  hint,
  onClose,
  submit,
  pending,
  error,
}: {
  open: boolean;
  title: string;
  label: string;
  required?: boolean;
  hint?: string;
  onClose: () => void;
  submit: (date: ISODate | null) => Promise<unknown>;
  pending: boolean;
  error: unknown;
}) {
  const [form] = Form.useForm();
  useEffect(() => {
    if (open) form.setFieldsValue({ date: fromIsoDate(today()) });
  }, [open, form]);
  const onSubmit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await submit(toIsoDate(v.date));
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };
  return (
    <FormDrawer open={open} onClose={onClose} title={title} onSubmit={() => void onSubmit()} submitting={pending} error={error} width={420}>
      {hint ? <Alert type="info" showIcon message={hint} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="date" label={label} rules={[{ required, message: label }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ decisions

/** Issue (employment known) or reissue (`reissueOf`) a decision. */
export function DecisionDrawer({
  open,
  employmentId,
  reissueOf,
  onClose,
  issue,
  reissue,
  pending,
  error,
}: {
  open: boolean;
  employmentId?: UUID;
  reissueOf?: {
    decisionNo?: string | null;
    effectiveDate: ISODate;
    signatoryName?: string | null;
    signatoryTitle?: string | null;
    version: number;
    legalBasis?: string | null;
  } | null;
  onClose: () => void;
  issue?: (body: IssueDecisionRequest) => Promise<unknown>;
  reissue?: (body: ReissueDecisionRequest) => Promise<unknown>;
  pending: boolean;
  error: unknown;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm();

  useEffect(() => {
    if (!open) return;
    form.resetFields();
    if (reissueOf) {
      form.setFieldsValue({
        effectiveDate: fromIsoDate(reissueOf.effectiveDate),
        signatoryName: reissueOf.signatoryName ?? undefined,
        signatoryTitle: reissueOf.signatoryTitle ?? undefined,
        legalBasis: reissueOf.legalBasis ?? undefined,
      });
    } else form.setFieldsValue({ effectiveDate: fromIsoDate(today()) });
  }, [open, reissueOf, form]);

  const onSubmit = async () => {
    let v;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      if (reissueOf && reissue) {
        await reissue({
          effectiveDate: toIsoDate(v.effectiveDate),
          signatoryName: v.signatoryName || null,
          signatoryTitle: v.signatoryTitle || null,
          version: reissueOf.version,
          legalBasis: v.legalBasis?.trim() || null,
        });
        fb.done(t('decisions.reissued'));
      } else if (issue && employmentId) {
        await issue({
          employmentId,
          decisionTypeCode: v.decisionTypeCode as DecisionType,
          effectiveDate: toIsoDate(v.effectiveDate) as ISODate,
          signatoryName: v.signatoryName || null,
          signatoryTitle: v.signatoryTitle || null,
          legalBasis: v.legalBasis?.trim() || null,
        });
        fb.done(t('decisions.issued'));
      }
      onClose();
    } catch (e) {
      applyFieldErrors(form, e);
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={reissueOf ? t('decisions.reissueTitle', { no: reissueOf.decisionNo ?? '' }) : t('decisions.create')}
      onSubmit={() => void onSubmit()}
      submitting={pending}
      error={error}
      width={480}
    >
      {reissueOf ? <Alert type="info" showIcon message={t('decisions.reissueHint')} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        {!reissueOf ? (
          <Form.Item name="decisionTypeCode" label={t('field.decisionType')} rules={[{ required: true, message: t('decisions.typeRequired') }]}>
            <Select showSearch optionFilterProp="label" options={DECISION_TYPES.filter((d) => !FLOW_ONLY_DECISION_TYPES.includes(d)).map((d) => ({ value: d, label: t(`decisionType.${d}`) }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="effectiveDate" label={t('field.effectiveDate')} rules={[{ required: !reissueOf, message: t('field.effectiveDate') }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="signatoryName" label={t('field.signatoryName')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="signatoryTitle" label={t('field.signatoryTitle')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <LegalBasisFormItem typeField={reissueOf ? undefined : 'decisionTypeCode'} />
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ art. 21 terms

/**
 * The Labour Code art. 21 terms written in the contract (BR-PPL-057): frozen at signing; pay terms hidden without the
 * compensation view; mandatory terms not filled in are flagged [verify-legal]. The CCCD is never shown here (it is
 * merged only into the generated document, for holders of the sensitive view).
 */
export function LabourTermsCard({ contract: c }: { contract: ContractView }) {
  const { t } = useTranslation(NS);
  const terms: LabourTerms = c.terms ?? {};
  const filled = new Set(terms.defaulted ?? []);
  const masked = c.payTermsMasked ? t('labourTerms.masked') : null;
  const fromMaster = (key: string, value: ReactNode) =>
    value && filled.has(key) ? (
      <Space size={4}>
        {value}
        <Tag>{t('labourTerms.fromMasterData')}</Tag>
      </Space>
    ) : (
      value
    );
  const allowances = terms.allowances?.length
    ? terms.allowances.map((a) => (a.amount != null ? `${a.name}: ${formatMoney(a.amount, terms.currencyCode ?? 'VND')}` : a.name)).join('; ')
    : null;
  return (
    <Card size="small" title={t('labourTerms.section')} style={{ marginBottom: 16 }}>
      {c.missingTerms?.length ? (
        <Alert
          type="warning"
          showIcon
          style={{ marginBottom: 12 }}
          message={t('labourTerms.missing', { terms: c.missingTerms.map((k) => t(`labourTerms.${k}`)).join(', ') })}
        />
      ) : null}
      <DescriptionList
        items={[
          { label: t('labourTerms.workplace'), value: fromMaster('workplace', terms.workplace) },
          { label: t('labourTerms.workingTime'), value: terms.workingTime },
          { label: t('labourTerms.payBasis'), value: masked ?? (terms.payBasis ? t(`labourTerms.payBasisOption.${terms.payBasis}`) : null) },
          {
            label: t('labourTerms.salaryAmount'),
            value: masked ?? fromMaster('salaryAmount', terms.salaryAmount != null ? formatMoney(terms.salaryAmount, terms.currencyCode ?? 'VND') : null),
          },
          { label: t('labourTerms.paymentMethod'), value: terms.paymentMethod },
          { label: t('labourTerms.paymentTiming'), value: terms.paymentTiming },
          { label: t('labourTerms.allowances'), value: fromMaster('allowances', allowances), span: 2 },
          { label: t('labourTerms.socialInsurance'), value: terms.socialInsurance },
          { label: t('labourTerms.employeeAddress'), value: fromMaster('employeeAddress', terms.employeeAddress) },
          { label: t('labourTerms.snapshotAt'), value: c.termsSnapshotAt ? formatDateTime(c.termsSnapshotAt) : t('labourTerms.notFrozen') },
        ]}
      />
    </Card>
  );
}
