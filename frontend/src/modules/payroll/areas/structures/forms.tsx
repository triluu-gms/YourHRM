import { Alert, Button, Checkbox, Col, DatePicker, Divider, Form, Input, InputNumber, Row, Select, Table } from 'antd';
import { DeleteOutlined, PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, MoneyInput, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import {
  clean,
  EmployeeCategorySelect,
  FormulaSelect,
  fromExclusiveEnd,
  GradeSelect,
  iso,
  LegalEntitySelect,
  PAY_NS,
  PayComponentSelect,
  PayGroupPicker,
  toExclusiveEnd,
} from '../../common';
import {
  CODE_PATTERN,
  CRITERION_PATTERN,
  SCALE_TYPES,
  STEP_PATTERN,
  type PayScale,
  type ScaleType,
  type Structure,
} from './api';
import { useAddBand, useAddStep, useSaveLines, useSaveScale, useSaveStructure } from './queries';
import { STRUCTURES_NS } from './i18n';

function patternRule(pattern: RegExp, message: string) {
  return {
    validator: (_: unknown, v?: string) => (!v || pattern.test(v.trim().toUpperCase()) ? Promise.resolve() : Promise.reject(new Error(message))),
  };
}

const upper = (v?: string | null) => clean(v)?.toUpperCase() ?? null;

function ValidityFields() {
  const { t } = useTranslation();
  const { t: tp } = useTranslation(PAY_NS);
  return (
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
    </Row>
  );
}

// ------------------------------------------------------------------------------------------------ structure

interface StructureValues {
  code?: string;
  name: string;
  priority: number;
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  legalEntityId?: UUID;
  gradeId?: UUID;
  employeeCategoryCode?: string;
  workerCategoryCode?: string;
  contractTypeCode?: string;
  payGroupId?: UUID;
}

/** BR-PAY-007: a structure applies to the employees matching its criteria; the lowest priority number wins. */
export function StructureDrawer({ structure, onClose, onSaved }: { structure?: Structure; onClose: () => void; onSaved?: (s: Structure) => void }) {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<StructureValues>();
  const save = useSaveStructure();
  const editing = !!structure;

  const submit = async () => {
    let v: StructureValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const saved = await save.mutateAsync({
        id: structure?.id,
        body: {
          code: editing ? structure.code : upper(v.code),
          name: v.name.trim(),
          priority: v.priority,
          validFrom: iso(v.validFrom) as string,
          validTo: toExclusiveEnd(v.lastDay),
          criteria: {
            legalEntityId: v.legalEntityId ?? null,
            gradeId: v.gradeId ?? null,
            employeeCategoryCode: v.employeeCategoryCode ?? null,
            workerCategoryCode: upper(v.workerCategoryCode),
            contractTypeCode: upper(v.contractTypeCode),
            payGroupId: v.payGroupId ?? null,
          },
          version: structure?.version ?? null,
        },
      });
      if (editing) fb.saved();
      else fb.created();
      onSaved?.(saved);
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  const c = structure?.criteria;
  return (
    <FormDrawer
      open
      onClose={onClose}
      width={720}
      title={editing ? ts('structure.editTitle', { code: structure.code }) : ts('structure.create')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<StructureValues>
        form={form}
        layout="vertical"
        initialValues={
          structure
            ? {
                code: structure.code,
                name: structure.name,
                priority: structure.priority,
                validFrom: dayjs(structure.validFrom),
                lastDay: fromExclusiveEnd(structure.validTo),
                legalEntityId: c?.legalEntityId ?? undefined,
                gradeId: c?.gradeId ?? undefined,
                employeeCategoryCode: c?.employeeCategoryCode ?? undefined,
                workerCategoryCode: c?.workerCategoryCode ?? undefined,
                contractTypeCode: c?.contractTypeCode ?? undefined,
                payGroupId: c?.payGroupId ?? undefined,
              }
            : { priority: 100, validFrom: dayjs().startOf('month') }
        }
      >
        <Row gutter={16}>
          <Col xs={24} md={8}>
            <Form.Item
              name="code"
              label={t('field.code')}
              rules={editing ? [] : [{ required: true, whitespace: true, message: tp('common.codeRequired') }, patternRule(CODE_PATTERN, ts('common.codeInvalid'))]}
            >
              <Input autoComplete="off" disabled={editing} style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={16}>
            <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }, { max: 200 }]}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="priority" label={ts('field.priority')} extra={ts('field.priorityHint')} rules={[{ required: true }]}>
              <InputNumber min={0} max={32767} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        <ValidityFields />
        <Divider orientation="left">{ts('structure.criteria')}</Divider>
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={ts('structure.criteriaHint')} />
        <Row gutter={16}>
          <Col xs={24} md={12}>
            <Form.Item name="legalEntityId" label={t('field.legalEntity')}>
              <LegalEntitySelect />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="payGroupId" label={ts('field.payGroup')}>
              <PayGroupPicker />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="gradeId" label={ts('field.grade')}>
              <GradeSelect />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="employeeCategoryCode" label={ts('field.employeeCategory')}>
              <EmployeeCategorySelect />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="workerCategoryCode" label={ts('field.workerCategory')} rules={[patternRule(CRITERION_PATTERN, ts('common.criterionInvalid'))]}>
              <Input style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="contractTypeCode" label={ts('field.contractType')} rules={[patternRule(CRITERION_PATTERN, ts('common.criterionInvalid'))]}>
              <Input style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </Col>
        </Row>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ lines

interface LineValues {
  componentId?: UUID;
  defaultAmount?: number | null;
  formulaId?: UUID | null;
  calcOrder?: number | null;
  mandatory?: boolean;
}

/** Replaces every line of a structure (default amount or a formula overriding the component's own). */
export function LinesDrawer({ structure, onClose }: { structure: Structure; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<{ lines: LineValues[] }>();
  const save = useSaveLines(structure.id);

  const submit = async () => {
    let v: { lines: LineValues[] };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        version: structure.version,
        lines: (v.lines ?? []).map((l, i) => ({
          componentId: l.componentId as UUID,
          defaultAmount: l.defaultAmount ?? null,
          formulaId: l.formulaId ?? null,
          calcOrder: l.calcOrder ?? (i + 1) * 10,
          mandatory: l.mandatory ?? true,
        })),
      });
      fb.saved();
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer
      open
      onClose={onClose}
      width={1000}
      title={ts('line.title', { code: structure.code })}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form
        form={form}
        layout="vertical"
        initialValues={{
          lines: structure.lines
            .slice()
            .sort((a, b) => a.calcOrder - b.calcOrder)
            .map((l) => ({ componentId: l.componentId, defaultAmount: l.defaultAmount ?? null, formulaId: l.formulaId ?? null, calcOrder: l.calcOrder, mandatory: l.mandatory })),
        }}
      >
        <Form.List name="lines">
          {(fields, { add, remove }) => (
            <>
              <Table
                size="small"
                pagination={false}
                rowKey="key"
                dataSource={fields}
                columns={[
                  {
                    title: ts('line.component'),
                    key: 'c',
                    width: 300,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'componentId']} style={{ margin: 0 }} rules={[{ required: true, message: ts('line.componentRequired') }]}>
                        <PayComponentSelect aria-label={ts('line.component')} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ts('line.defaultAmount'),
                    key: 'a',
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'defaultAmount']} style={{ margin: 0 }}>
                        <MoneyInput aria-label={ts('line.defaultAmount')} style={{ width: '100%' }} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ts('line.formula'),
                    key: 'f',
                    width: 220,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'formulaId']} style={{ margin: 0 }}>
                        <FormulaSelect aria-label={ts('line.formula')} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ts('line.calcOrder'),
                    key: 'o',
                    width: 90,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'calcOrder']} style={{ margin: 0 }}>
                        <InputNumber aria-label={ts('line.calcOrder')} precision={0} style={{ width: '100%' }} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: ts('line.mandatory'),
                    key: 'm',
                    width: 90,
                    render: (_, f) => (
                      <Form.Item name={[f.name, 'mandatory']} valuePropName="checked" style={{ margin: 0 }}>
                        <Checkbox aria-label={ts('line.mandatory')} />
                      </Form.Item>
                    ),
                  },
                  {
                    title: '',
                    key: 'x',
                    width: 50,
                    render: (_, f) => <Button size="small" type="text" danger icon={<DeleteOutlined />} aria-label={t('action.delete')} onClick={() => remove(f.name)} />,
                  },
                ]}
              />
              <Button style={{ marginTop: 8 }} icon={<PlusOutlined />} onClick={() => add({ mandatory: true })}>
                {ts('line.add')}
              </Button>
            </>
          )}
        </Form.List>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ pay scale

interface ScaleValues {
  code?: string;
  name: string;
  legalEntityId?: UUID;
  scaleType: ScaleType;
  baseParamKey?: string;
  baseAmount?: number | null;
  registeredRef?: string;
  status: 'DRAFT' | 'ACTIVE' | 'INACTIVE';
}

export function ScaleDrawer({ scale, onClose, onSaved }: { scale?: PayScale; onClose: () => void; onSaved?: (s: PayScale) => void }) {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<ScaleValues>();
  const save = useSaveScale();
  const scaleType = Form.useWatch('scaleType', form);
  const editing = !!scale;

  const submit = async () => {
    let v: ScaleValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const coefficient = v.scaleType === 'COEFFICIENT';
    try {
      const saved = await save.mutateAsync({
        id: scale?.id,
        body: {
          code: editing ? scale.code : upper(v.code),
          name: v.name.trim(),
          legalEntityId: v.legalEntityId ?? null,
          scaleType: v.scaleType,
          baseParamKey: coefficient ? clean(v.baseParamKey) : null,
          baseAmount: coefficient ? (v.baseAmount ?? null) : null,
          registeredRef: clean(v.registeredRef),
          status: editing ? v.status : null,
          version: scale?.version ?? null,
        },
      });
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
      title={editing ? ts('scale.editTitle', { code: scale.code }) : ts('scale.create')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
    >
      <Form<ScaleValues>
        form={form}
        layout="vertical"
        initialValues={
          scale
            ? {
                ...scale,
                legalEntityId: scale.legalEntityId ?? undefined,
                baseParamKey: scale.baseParamKey ?? undefined,
                registeredRef: scale.registeredRef ?? undefined,
              }
            : { scaleType: 'AMOUNT', status: 'ACTIVE' }
        }
      >
        <Form.Item
          name="code"
          label={t('field.code')}
          rules={editing ? [] : [{ required: true, whitespace: true, message: tp('common.codeRequired') }, patternRule(CODE_PATTERN, ts('common.codeInvalid'))]}
        >
          <Input autoComplete="off" disabled={editing} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="name" label={t('field.name')} rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }, { max: 200 }]}>
          <Input />
        </Form.Item>
        <Form.Item name="legalEntityId" label={t('field.legalEntity')} extra={ts('scale.legalEntityHint')}>
          <LegalEntitySelect />
        </Form.Item>
        <Form.Item name="scaleType" label={ts('scale.type')} extra={ts(`scale.typeHint.${scaleType ?? 'AMOUNT'}`)}>
          <Select disabled={editing} options={SCALE_TYPES.map((s) => ({ value: s, label: ts(`scale.typeName.${s}`) }))} />
        </Form.Item>
        {scaleType === 'COEFFICIENT' ? (
          <>
            <Form.Item name="baseParamKey" label={ts('scale.baseParamKey')} extra={ts('scale.baseParamKeyHint')}>
              <Input style={{ fontFamily: 'monospace' }} placeholder="SALARY.BASE_PUBLIC" />
            </Form.Item>
            <Form.Item
              name="baseAmount"
              label={ts('scale.baseAmount')}
              dependencies={['baseParamKey']}
              rules={[
                ({ getFieldValue }) => ({
                  validator: (_, v) =>
                    v != null || clean(getFieldValue('baseParamKey') as string | undefined) ? Promise.resolve() : Promise.reject(new Error(ts('scale.baseRequired'))),
                }),
              ]}
            >
              <MoneyInput style={{ width: '100%' }} />
            </Form.Item>
          </>
        ) : null}
        <Form.Item name="registeredRef" label={ts('scale.registeredRef')} extra={ts('scale.registeredRefHint')} rules={[{ max: 200 }]}>
          <Input />
        </Form.Item>
        {editing ? (
          <Form.Item name="status" label={t('field.status')}>
            <Select options={(['DRAFT', 'ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))} />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ step

interface StepValues {
  gradeId?: UUID;
  stepCode: string;
  stepNo: number;
  amount?: number | null;
  coefficient?: number | null;
  monthsToNextStep?: number | null;
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  closePrevious: boolean;
}

/** A step from a date; `closePrevious` ends the open-ended same step the day before. */
export function StepDrawer({ scale, nextNo, onClose }: { scale: PayScale; nextNo: number; onClose: () => void }) {
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<StepValues>();
  const add = useAddStep(scale.id);
  const coefficient = scale.scaleType === 'COEFFICIENT';

  const submit = async () => {
    let v: StepValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await add.mutateAsync({
        gradeId: v.gradeId ?? null,
        stepCode: v.stepCode.trim().toUpperCase(),
        stepNo: v.stepNo,
        amount: coefficient ? null : (v.amount ?? null),
        coefficient: coefficient ? (v.coefficient ?? null) : null,
        monthsToNextStep: v.monthsToNextStep ?? null,
        validFrom: iso(v.validFrom) as string,
        validTo: toExclusiveEnd(v.lastDay),
        closePrevious: !!v.closePrevious,
      });
      fb.created();
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} title={ts('step.create', { code: scale.code })} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form<StepValues>
        form={form}
        layout="vertical"
        initialValues={{ stepNo: nextNo, stepCode: `B${nextNo}`, validFrom: dayjs().startOf('month'), closePrevious: true }}
      >
        <Form.Item name="gradeId" label={ts('field.grade')} extra={ts('step.gradeHint')}>
          <GradeSelect />
        </Form.Item>
        <Row gutter={16}>
          <Col xs={12}>
            <Form.Item
              name="stepCode"
              label={ts('step.code')}
              rules={[{ required: true, whitespace: true, message: ts('step.codeRequired') }, patternRule(STEP_PATTERN, ts('step.codeInvalid'))]}
            >
              <Input style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </Col>
          <Col xs={12}>
            <Form.Item name="stepNo" label={ts('step.no')} rules={[{ required: true }]}>
              <InputNumber min={1} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>
        {coefficient ? (
          <Form.Item name="coefficient" label={ts('step.coefficient')} rules={[{ required: true, message: ts('step.valueRequired') }]}>
            <InputNumber min={0} step={0.01} precision={4} style={{ width: '100%' }} />
          </Form.Item>
        ) : (
          <Form.Item name="amount" label={ts('step.amount')} rules={[{ required: true, message: ts('step.valueRequired') }]}>
            <MoneyInput style={{ width: '100%' }} />
          </Form.Item>
        )}
        <Form.Item name="monthsToNextStep" label={ts('step.monthsToNextStep')}>
          <InputNumber min={1} max={600} precision={0} style={{ width: '100%' }} />
        </Form.Item>
        <ValidityFields />
        <Form.Item name="closePrevious" valuePropName="checked">
          <Checkbox>{ts('common.closePrevious')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ band

interface BandValues {
  gradeId: UUID;
  legalEntityId?: UUID;
  min?: number | null;
  mid?: number | null;
  max?: number | null;
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  closePrevious: boolean;
}

/** A min / mid / max pay band of a grade (optionally per legal entity) from a date. */
export function BandDrawer({ gradeId, onClose }: { gradeId?: UUID; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: ts } = useTranslation(STRUCTURES_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<BandValues>();
  const add = useAddBand();

  const submit = async () => {
    let v: BandValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await add.mutateAsync({
        gradeId: v.gradeId,
        legalEntityId: v.legalEntityId ?? null,
        min: v.min ?? null,
        mid: v.mid ?? null,
        max: v.max ?? null,
        validFrom: iso(v.validFrom) as string,
        validTo: toExclusiveEnd(v.lastDay),
        closePrevious: !!v.closePrevious,
      });
      fb.created();
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  const ordered = ({ getFieldValue }: { getFieldValue: (n: string) => unknown }) => ({
    validator: () => {
      const [lo, mi, hi] = ['min', 'mid', 'max'].map((n) => getFieldValue(n) as number | null | undefined);
      const vals = [lo, mi, hi].filter((x): x is number => x != null);
      return vals.every((x, i) => i === 0 || x >= (vals[i - 1] as number)) ? Promise.resolve() : Promise.reject(new Error(ts('band.order')));
    },
  });

  return (
    <FormDrawer open onClose={onClose} title={ts('band.create')} onSubmit={() => void submit()} submitting={add.isPending} error={add.error}>
      <Form<BandValues> form={form} layout="vertical" initialValues={{ gradeId, validFrom: dayjs().startOf('year'), closePrevious: true }}>
        <Form.Item name="gradeId" label={ts('field.grade')} rules={[{ required: true, message: ts('band.gradeRequired') }]}>
          <GradeSelect />
        </Form.Item>
        <Form.Item name="legalEntityId" label={t('field.legalEntity')} extra={ts('band.legalEntityHint')}>
          <LegalEntitySelect />
        </Form.Item>
        <Row gutter={16}>
          {(['min', 'mid', 'max'] as const).map((n) => (
            <Col xs={8} key={n}>
              <Form.Item name={n} label={ts(`band.${n}`)} dependencies={['min', 'mid', 'max']} rules={[ordered]}>
                <MoneyInput style={{ width: '100%' }} />
              </Form.Item>
            </Col>
          ))}
        </Row>
        <ValidityFields />
        <Form.Item name="closePrevious" valuePropName="checked">
          <Checkbox>{ts('common.closePrevious')}</Checkbox>
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
