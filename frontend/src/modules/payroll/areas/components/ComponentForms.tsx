import { useState } from 'react';
import { Alert, Checkbox, Col, DatePicker, Divider, Form, Input, InputNumber, Modal, Row, Select, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { FormDrawer, MoneyInput, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { clean, FormulaSelect, fromExclusiveEnd, iso, PAY_NS, toExclusiveEnd } from '../../common';
import {
  BOOLEAN_FLAGS,
  CALC_METHODS,
  CAP_PERIODS,
  COMPONENT_CODE_PATTERN,
  COMPONENT_TYPES,
  GROSS_NET_SCOPES,
  LOCKED_FLAG_CODES,
  LOCKED_FLAGS,
  NON_PRORATED_RULES,
  PIT_TREATMENTS,
  PRORATION_BASES,
  ROUNDING_MODES,
  ROUNDING_UNITS,
  type CalcMethod,
  type ComponentType,
  type ComponentVersion,
  type PayComponent,
  type PitTreatment,
} from './api';
import { useActivateVersion, useCreateComponent, useSaveVersion, useSupersedeVersion, useUpdateComponent } from './queries';
import { COMPONENTS_NS } from './i18n';

// ------------------------------------------------------------------------------------------------ component

interface ComponentValues {
  code?: string;
  nameVi: string;
  nameEn?: string;
  type: ComponentType;
  contractAllowance: boolean;
}

/** Creates a component, or edits its names / type / contract-allowance flag (code is fixed once created). */
export function ComponentDrawer({
  component,
  onClose,
  onSaved,
}: {
  component?: PayComponent;
  onClose: () => void;
  onSaved?: (c: PayComponent) => void;
}) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ComponentValues>();
  const create = useCreateComponent();
  const update = useUpdateComponent(component?.id ?? '');
  const editing = !!component;
  const mutation = editing ? update : create;

  const submit = async () => {
    let v: ComponentValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const body = {
        code: editing ? component.code : (clean(v.code)?.toUpperCase() ?? null),
        nameVi: v.nameVi.trim(),
        nameEn: clean(v.nameEn),
        type: v.type,
        contractAllowance: !!v.contractAllowance,
        status: editing ? component.status : null,
        version: editing ? component.version : null,
      };
      const saved = editing ? await update.mutateAsync(body) : await create.mutateAsync(body);
      if (editing) fb.saved();
      else fb.created();
      onSaved?.(saved);
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      title={editing ? tc('component.editTitle', { code: component.code }) : tc('component.create')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
    >
      <Form<ComponentValues>
        form={form}
        layout="vertical"
        initialValues={
          component
            ? {
                code: component.code,
                nameVi: component.nameVi,
                nameEn: component.nameEn ?? undefined,
                type: component.type,
                contractAllowance: component.contractAllowance,
              }
            : { type: 'ALLOWANCE', contractAllowance: false }
        }
      >
        <Form.Item
          name="code"
          label={t('field.code')}
          extra={editing ? tc('component.codeFixed') : tc('component.codeHint')}
          rules={
            editing
              ? []
              : [
                  { required: true, whitespace: true, message: tp('common.codeRequired') },
                  {
                    validator: (_, value?: string) =>
                      !value || COMPONENT_CODE_PATTERN.test(value.trim().toUpperCase())
                        ? Promise.resolve()
                        : Promise.reject(new Error(tp('common.codeInvalid'))),
                  },
                ]
          }
        >
          <Input autoComplete="off" disabled={editing} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item
          name="nameVi"
          label={t('field.nameVi')}
          rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }, { max: 200 }]}
        >
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('field.nameEn')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="type" label={tc('field.type')} rules={[{ required: true }]}>
          <Select
            disabled={component?.system}
            options={COMPONENT_TYPES.map((x) => ({ value: x, label: tc(`type.${x}`) }))}
          />
        </Form.Item>
        <Form.Item name="contractAllowance" valuePropName="checked" extra={tc('field.contractAllowanceHint')}>
          <Checkbox>{tc('field.contractAllowance')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ version

interface VersionValues {
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  calcMethod: CalcMethod;
  formulaId?: string | null;
  defaultAmount?: number | null;
  roundingMode: string;
  roundingUnit: number;
  payslipGroup?: string;
  displayOrder?: number | null;
  showOnPayslip: boolean;
  pitTreatment: PitTreatment;
  pitCapParamKey?: string;
  pitCapAmount?: number | null;
  pitCapPeriod?: string | null;
  prorated: boolean;
  prorationBasis?: string | null;
  nonProratedRule?: string | null;
  nonProratedThresholdDays?: number | null;
  grossNetScope: string;
  siBasis: boolean;
  tuBasis: boolean;
  thirteenthMonthBasis: boolean;
  leavePayBasis: boolean;
  severanceBasis: boolean;
  otRateBasis: boolean;
  netGuaranteed: boolean;
}

function toValues(v: ComponentVersion): VersionValues {
  const f = v.flags;
  return {
    validFrom: dayjs(v.validFrom),
    lastDay: fromExclusiveEnd(v.validTo),
    calcMethod: v.calcMethod,
    formulaId: v.formulaId ?? null,
    defaultAmount: v.defaultAmount ?? null,
    roundingMode: v.roundingMode,
    roundingUnit: v.roundingUnit,
    payslipGroup: v.payslipGroup ?? undefined,
    displayOrder: v.displayOrder,
    showOnPayslip: v.showOnPayslip,
    pitTreatment: f.pitTreatment,
    pitCapParamKey: f.pitCapParamKey ?? undefined,
    pitCapAmount: f.pitCapAmount ?? null,
    pitCapPeriod: f.pitCapPeriod ?? null,
    prorated: f.prorated,
    prorationBasis: f.prorationBasis ?? null,
    nonProratedRule: f.nonProratedRule ?? null,
    nonProratedThresholdDays: f.nonProratedThresholdDays ?? null,
    grossNetScope: f.grossNetScope,
    siBasis: f.siBasis,
    tuBasis: f.tuBasis,
    thirteenthMonthBasis: f.thirteenthMonthBasis,
    leavePayBasis: f.leavePayBasis,
    severanceBasis: f.severanceBasis,
    otRateBasis: f.otRateBasis,
    netGuaranteed: f.netGuaranteed,
  };
}

const DEFAULTS: Partial<VersionValues> = {
  calcMethod: 'FIXED',
  roundingMode: 'HALF_UP',
  roundingUnit: 1,
  displayOrder: 0,
  showOnPayslip: true,
  pitTreatment: 'TAXABLE',
  prorated: false,
  grossNetScope: 'BOTH',
  siBasis: false,
  tuBasis: false,
  thirteenthMonthBasis: false,
  leavePayBasis: false,
  severanceBasis: false,
  otRateBasis: false,
  netGuaranteed: false,
};

/**
 * A new DRAFT version, or a change to a DRAFT (a PUT replaces the whole draft, flags included). The flags of BR-PAY-002
 * are independent: a PIT-exempt allowance can still be in the SI basis, and so on.
 */
export function VersionDrawer({
  component,
  version,
  onClose,
}: {
  component: PayComponent;
  version?: ComponentVersion;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<VersionValues>();
  const save = useSaveVersion(component.id);
  const calcMethod = Form.useWatch('calcMethod', form);
  const pitTreatment = Form.useWatch('pitTreatment', form);
  const prorated = Form.useWatch('prorated', form);
  const nonProratedRule = Form.useWatch('nonProratedRule', form);
  const editing = !!version;
  // PAY-P2-27: the PIT / SI flags of some system components are fixed by the vendor (the server refuses changes)
  const flagsLocked = component.system && LOCKED_FLAG_CODES.includes(component.code);

  const submit = async () => {
    let v: VersionValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const partial = v.pitTreatment === 'PARTIAL_EXEMPT';
    try {
      await save.mutateAsync({
        versionId: version?.id,
        body: {
          validFrom: iso(v.validFrom) as string,
          validTo: toExclusiveEnd(v.lastDay),
          calcMethod: v.calcMethod,
          formulaId: v.calcMethod === 'FORMULA' ? (v.formulaId ?? null) : null,
          defaultAmount: v.calcMethod === 'FIXED' ? (v.defaultAmount ?? null) : null,
          currencyCode: 'VND',
          roundingMode: v.roundingMode,
          roundingUnit: v.roundingUnit,
          payslipGroup: clean(v.payslipGroup),
          displayOrder: v.displayOrder ?? 0,
          showOnPayslip: v.showOnPayslip,
          flags: {
            pitTreatment: v.pitTreatment,
            pitCapParamKey: partial ? clean(v.pitCapParamKey) : null,
            pitCapAmount: partial ? (v.pitCapAmount ?? null) : null,
            pitCapPeriod: partial ? ((v.pitCapPeriod as 'MONTH' | 'YEAR' | null) ?? null) : null,
            prorated: v.prorated,
            prorationBasis: v.prorated ? (v.prorationBasis ?? null) : null,
            nonProratedRule: v.prorated ? null : (v.nonProratedRule ?? null),
            nonProratedThresholdDays:
              !v.prorated && v.nonProratedRule === 'THRESHOLD' ? (v.nonProratedThresholdDays ?? null) : null,
            grossNetScope: v.grossNetScope as 'GROSS' | 'NET' | 'BOTH',
            siBasis: v.siBasis,
            tuBasis: v.tuBasis,
            thirteenthMonthBasis: v.thirteenthMonthBasis,
            leavePayBasis: v.leavePayBasis,
            severanceBasis: v.severanceBasis,
            otRateBasis: v.otRateBasis,
            netGuaranteed: v.netGuaranteed,
          },
          version: version?.version ?? null,
        },
      });
      if (editing) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      width={720}
      title={editing ? tc('version.editTitle', { code: component.code }) : tc('version.create', { code: component.code })}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<VersionValues> form={form} layout="vertical" initialValues={version ? toValues(version) : flagsLocked ? { ...DEFAULTS, pitTreatment: 'EXEMPT' } : DEFAULTS}>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true, message: tp('common.validFromRequired') }]}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="lastDay" label={tp('common.lastDay')} extra={tp('common.lastDayHint')}>
              <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="calcMethod" label={tc('field.calcMethod')} rules={[{ required: true }]}>
              <Select options={CALC_METHODS.map((m) => ({ value: m, label: tc(`calcMethod.${m}`) }))} />
            </Form.Item>
          </Col>
          {calcMethod === 'FORMULA' ? (
            <Col xs={24} md={12}>
              <Form.Item name="formulaId" label={tc('field.formula')} rules={[{ required: true, message: tc('version.formulaRequired') }]}>
                <FormulaSelect />
              </Form.Item>
            </Col>
          ) : null}
          {calcMethod === 'FIXED' ? (
            <Col xs={24} md={12}>
              <Form.Item name="defaultAmount" label={tc('field.defaultAmount')}>
                <MoneyInput style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          ) : null}
          <Col xs={12} md={6}>
            <Form.Item name="roundingMode" label={tc('field.roundingMode')}>
              <Select options={ROUNDING_MODES.map((m) => ({ value: m, label: tc(`roundingMode.${m}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={12} md={6}>
            <Form.Item name="roundingUnit" label={tc('field.roundingUnit')}>
              <Select options={ROUNDING_UNITS.map((u) => ({ value: u, label: String(u) }))} />
            </Form.Item>
          </Col>
        </Row>

        <Divider orientation="left">{tc('version.pitSection')}</Divider>
        {flagsLocked ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tc('version.flagsLocked')} /> : null}
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="pitTreatment" label={tc('field.pitTreatment')}>
              <Select disabled={flagsLocked} options={PIT_TREATMENTS.map((p) => ({ value: p, label: tc(`pitTreatment.${p}`) }))} />
            </Form.Item>
          </Col>
          {pitTreatment === 'PARTIAL_EXEMPT' ? (
            <>
              <Col xs={24} md={12}>
                <Form.Item name="pitCapPeriod" label={tc('field.pitCapPeriod')}>
                  <Select allowClear options={CAP_PERIODS.map((p) => ({ value: p, label: tc(`capPeriod.${p}`) }))} />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item name="pitCapParamKey" label={tc('field.pitCapParamKey')} extra={tc('version.capKeyHint')}>
                  <Input style={{ fontFamily: 'monospace' }} placeholder="PIT.EXEMPT.MEAL_MONTHLY" />
                </Form.Item>
              </Col>
              <Col xs={24} md={12}>
                <Form.Item
                  name="pitCapAmount"
                  label={tc('field.pitCapAmount')}
                  extra={tc('version.capAmountHint')}
                  dependencies={['pitCapParamKey']}
                  rules={[
                    ({ getFieldValue }) => ({
                      validator: (_, value) =>
                        value != null || clean(getFieldValue('pitCapParamKey') as string | undefined)
                          ? Promise.resolve()
                          : Promise.reject(new Error(tc('version.capRequired'))),
                    }),
                  ]}
                >
                  <MoneyInput style={{ width: '100%' }} />
                </Form.Item>
              </Col>
            </>
          ) : null}
        </Row>

        <Divider orientation="left">{tc('version.prorationSection')}</Divider>
        <Row gutter={16}>
          <Col xs={24}>
            <Form.Item name="prorated" valuePropName="checked">
              <Checkbox>{tc('flag.prorated')}</Checkbox>
            </Form.Item>
          </Col>
          {prorated ? (
            <Col xs={24} md={12}>
              <Form.Item name="prorationBasis" label={tc('field.prorationBasis')} rules={[{ required: true, message: tc('version.prorationRequired') }]}>
                <Select options={PRORATION_BASES.map((p) => ({ value: p, label: tc(`prorationBasis.${p}`) }))} />
              </Form.Item>
            </Col>
          ) : (
            <>
              <Col xs={24} md={12}>
                <Form.Item name="nonProratedRule" label={tc('field.nonProratedRule')}>
                  <Select allowClear options={NON_PRORATED_RULES.map((p) => ({ value: p, label: tc(`nonProratedRule.${p}`) }))} />
                </Form.Item>
              </Col>
              {nonProratedRule === 'THRESHOLD' ? (
                <Col xs={24} md={12}>
                  <Form.Item
                    name="nonProratedThresholdDays"
                    label={tc('field.nonProratedThresholdDays')}
                    rules={[{ required: true, message: tc('version.thresholdRequired') }]}
                  >
                    <InputNumber min={0} max={31} step={0.5} style={{ width: '100%' }} />
                  </Form.Item>
                </Col>
              ) : null}
            </>
          )}
        </Row>

        <Divider orientation="left">{tc('version.basisSection')}</Divider>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="grossNetScope" label={tc('field.grossNetScope')}>
              <Select options={GROSS_NET_SCOPES.map((g) => ({ value: g, label: tc(`grossNetScope.${g}`) }))} />
            </Form.Item>
          </Col>
          <Col xs={24}>
            <Row>
              {BOOLEAN_FLAGS.map((f) => (
                <Col xs={24} md={12} key={f}>
                  <Form.Item name={f} valuePropName="checked" style={{ marginBottom: 4 }}>
                    <Checkbox disabled={flagsLocked && LOCKED_FLAGS.includes(f)}>{tc(`flag.${f}`)}</Checkbox>
                  </Form.Item>
                </Col>
              ))}
            </Row>
          </Col>
        </Row>

        <Divider orientation="left">{tc('version.payslipSection')}</Divider>
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="payslipGroup" label={tc('field.payslipGroup')} rules={[{ max: 40 }]}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={12} md={6}>
            <Form.Item name="displayOrder" label={tc('field.displayOrder')}>
              <InputNumber precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={12} md={6}>
            <Form.Item name="showOnPayslip" valuePropName="checked" label=" ">
              <Checkbox>{tc('field.showOnPayslip')}</Checkbox>
            </Form.Item>
          </Col>
        </Row>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ lifecycle

/** Activates a DRAFT; `closeOpenEnded` ends the open-ended ACTIVE version on the day before. */
export function ActivateModal({
  component,
  version,
  endsOther,
  onClose,
}: {
  component: PayComponent;
  version: ComponentVersion;
  endsOther: boolean;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const activate = useActivateVersion(component.id);
  const [closeOpenEnded, setCloseOpenEnded] = useState(endsOther);
  const submit = async () => {
    try {
      const r = await activate.mutateAsync({ versionId: version.id, version: version.version, closeOpenEnded });
      fb.done(r.ended ? tc('version.activatedEnded') : tc('version.activated'));
      onClose();
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={tc('version.activateTitle', { code: component.code })}
      onCancel={onClose}
      onOk={() => void submit()}
      okText={tc('version.activate')}
      cancelText={t('action.cancel')}
      confirmLoading={activate.isPending}
    >
      {activate.error ? <ProblemAlert error={activate.error} style={{ marginBottom: 12 }} /> : null}
      <Typography.Paragraph>{tc('version.activateHint')}</Typography.Paragraph>
      <Checkbox checked={closeOpenEnded} onChange={(e) => setCloseOpenEnded(e.target.checked)}>
        {tp('common.closeOpenEnded')}
      </Checkbox>
    </Modal>
  );
}

/** Copies an ACTIVE version into a DRAFT successor from a date, to be changed then activated. */
export function SupersedeModal({
  component,
  version,
  onClose,
  onCreated,
}: {
  component: PayComponent;
  version: ComponentVersion;
  onClose: () => void;
  onCreated: (v: ComponentVersion) => void;
}) {
  const { t } = useTranslation();
  const { t: tc } = useTranslation(COMPONENTS_NS);
  const fb = useFeedback();
  const supersede = useSupersedeVersion(component.id);
  const [validFrom, setValidFrom] = useState<Dayjs | null>(dayjs().add(1, 'month').startOf('month'));
  const submit = async () => {
    if (!validFrom) return;
    try {
      const created = await supersede.mutateAsync({ versionId: version.id, validFrom: iso(validFrom) as string });
      fb.created();
      onCreated(created);
    } catch {
      // shown in the modal
    }
  };
  return (
    <Modal
      open
      title={tc('version.supersedeTitle', { code: component.code })}
      onCancel={onClose}
      onOk={() => void submit()}
      okButtonProps={{ disabled: !validFrom }}
      okText={tc('version.supersede')}
      cancelText={t('action.cancel')}
      confirmLoading={supersede.isPending}
    >
      {supersede.error ? <ProblemAlert error={supersede.error} style={{ marginBottom: 12 }} /> : null}
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tc('version.supersedeHint')} />
      <DatePicker
        aria-label={t('field.validFrom')}
        format={DATE_FORMAT}
        value={validFrom}
        onChange={setValidFrom}
        style={{ width: '100%' }}
      />
    </Modal>
  );
}
