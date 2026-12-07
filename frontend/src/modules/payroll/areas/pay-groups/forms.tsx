import type { CSSProperties } from 'react';
import { Alert, Checkbox, Col, DatePicker, Divider, Form, Input, InputNumber, Radio, Row, Select } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import {
  clean,
  EmployeeCategorySelect,
  EmployeeSelect,
  fromExclusiveEnd,
  iso,
  LegalEntitySelect,
  LocationSelect,
  PAY_NS,
  toExclusiveEnd,
} from '../../common';
import {
  CODE_PATTERN,
  METHODS_WITH_VALUE,
  STD_DAY_METHODS,
  type AssignmentRule,
  type PayGroup,
  type PayGroupBody,
  type StdDayMethod,
} from './api';
import { useAssign, useBankAccounts, useChangeStdDayMethod, useCreatePayGroup, usePayGroups, useSaveRule, useUpdatePayGroup } from './queries';
import { GROUPS_NS } from './i18n';

// ------------------------------------------------------------------------------------------------ pickers

export function PayGroupSelect({
  legalEntityId,
  ...props
}: { legalEntityId?: UUID | null; value?: UUID; onChange?: (v: UUID) => void; disabled?: boolean; style?: CSSProperties; allowClear?: boolean; placeholder?: string }) {
  const q = usePayGroups(legalEntityId ?? undefined, 'ACTIVE');
  return (
    <Select<UUID>
      showSearch
      optionFilterProp="label"
      loading={q.isLoading}
      options={(q.data ?? []).map((g) => ({ value: g.id, label: `${g.code} – ${g.nameVi}` }))}
      {...props}
    />
  );
}

function BankAccountSelect({ legalEntityId, ...props }: { legalEntityId?: UUID; value?: UUID; onChange?: (v: UUID) => void }) {
  const q = useBankAccounts(legalEntityId);
  return (
    <Select<UUID>
      allowClear
      disabled={!legalEntityId}
      loading={q.isLoading}
      options={(q.data ?? [])
        .filter((a) => a.status === 'ACTIVE')
        .map((a) => ({
          value: a.id,
          label: `${a.bankShortName ?? a.bankCode} ••••${a.accountNoLast4}${a.accountName ? ` – ${a.accountName}` : ''}`,
        }))}
      {...props}
    />
  );
}

// ------------------------------------------------------------------------------------------------ pay group

interface GroupValues {
  code?: string;
  nameVi: string;
  nameEn?: string;
  legalEntityId: UUID;
  periodStartDay: number;
  attendanceCutoffDay?: number | null;
  otCutoffDay?: number | null;
  payDay: number;
  payDayMonthOffset: number;
  attCloseOffsetWd: number;
  approvalOffsetWd: number;
  stdDayMethod: StdDayMethod;
  stdDayValue?: number | null;
  payerBankAccountId?: UUID | null;
  approvalFlowCode?: string;
  payslipTemplateCode?: string;
  confidential: boolean;
  status: 'ACTIVE' | 'INACTIVE';
}

/**
 * Creates a pay group or edits it. Once a run used the group (`structureLocked`) the legal entity and period start day
 * are fixed; the standard-day method of an existing group changes through {@link StdDayMethodDrawer} (from a date).
 */
export function PayGroupDrawer({ group, onClose, onSaved }: { group?: PayGroup; onClose: () => void; onSaved?: (g: PayGroup) => void }) {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<GroupValues>();
  const create = useCreatePayGroup();
  const update = useUpdatePayGroup(group?.id ?? '');
  const editing = !!group;
  const mutation = editing ? update : create;
  const legalEntityId = Form.useWatch('legalEntityId', form);
  const method = Form.useWatch('stdDayMethod', form);

  const submit = async () => {
    let v: GroupValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const method = editing ? group.stdDayMethod : v.stdDayMethod;
    const body: PayGroupBody = {
      code: editing ? group.code : (clean(v.code)?.toUpperCase() ?? null),
      nameVi: v.nameVi.trim(),
      nameEn: clean(v.nameEn),
      legalEntityId: v.legalEntityId,
      frequency: 'MONTHLY',
      periodStartDay: v.periodStartDay,
      attendanceCutoffDay: v.attendanceCutoffDay ?? null,
      otCutoffDay: v.otCutoffDay ?? null,
      payDay: v.payDay,
      payDayMonthOffset: v.payDayMonthOffset,
      attCloseOffsetWd: v.attCloseOffsetWd,
      approvalOffsetWd: v.approvalOffsetWd,
      stdDayMethod: method,
      stdDayValue: editing ? (group.stdDayValue ?? null) : METHODS_WITH_VALUE.includes(method) ? (v.stdDayValue ?? null) : null,
      payerBankAccountId: v.payerBankAccountId ?? null,
      approvalFlowCode: clean(v.approvalFlowCode),
      payslipTemplateCode: clean(v.payslipTemplateCode)?.toUpperCase() ?? null,
      confidential: !!v.confidential,
      status: editing ? v.status : null,
      version: group?.version ?? null,
    };
    try {
      if (editing) {
        const r = await update.mutateAsync(body);
        fb.saved(r.republishedYears.length > 0 ? tg('group.republished', { years: r.republishedYears.join(', ') }) : undefined);
        onSaved?.(r.group);
      } else {
        const g = await create.mutateAsync(body);
        fb.created();
        onSaved?.(g);
      }
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  const initial: Partial<GroupValues> = group
    ? {
        ...group,
        nameEn: group.nameEn ?? undefined,
        approvalFlowCode: group.approvalFlowCode ?? undefined,
        payslipTemplateCode: group.payslipTemplateCode ?? undefined,
      }
    : {
        periodStartDay: 1,
        payDay: 5,
        payDayMonthOffset: 1,
        attCloseOffsetWd: 2,
        approvalOffsetWd: 5,
        stdDayMethod: 'FIXED_DAYS',
        stdDayValue: 26,
        confidential: false,
        status: 'ACTIVE',
      };

  return (
    <FormDrawer
      open
      onClose={onClose}
      width={720}
      title={editing ? tg('group.editTitle', { code: group.code }) : tg('group.create')}
      onSubmit={() => void submit()}
      submitting={mutation.isPending}
      error={mutation.error}
    >
      {group?.structureLocked ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tg('group.structureLocked')} /> : null}
      <Form<GroupValues> form={form} layout="vertical" initialValues={initial}>
        <Row gutter={16}>
          <Col xs={24} md={8}>
            <Form.Item
              name="code"
              label={t('field.code')}
              rules={
                editing
                  ? []
                  : [
                      { required: true, whitespace: true, message: tp('common.codeRequired') },
                      {
                        validator: (_, value?: string) =>
                          !value || CODE_PATTERN.test(value.trim().toUpperCase()) ? Promise.resolve() : Promise.reject(new Error(tp('common.codeInvalid'))),
                      },
                    ]
              }
            >
              <Input autoComplete="off" disabled={editing} style={{ fontFamily: 'monospace' }} placeholder="VP_HN" />
            </Form.Item>
          </Col>
          <Col xs={24} md={16}>
            <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true, message: tp('common.legalEntityRequired') }]}>
              <LegalEntitySelect disabled={group?.structureLocked} onChange={() => form.setFieldValue('payerBankAccountId', undefined)} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="nameVi" label={t('field.nameVi')} rules={[{ required: true, whitespace: true, message: tp('common.nameRequired') }, { max: 200 }]}>
              <Input />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="nameEn" label={t('field.nameEn')} rules={[{ max: 200 }]}>
              <Input />
            </Form.Item>
          </Col>
        </Row>

        <Divider orientation="left">{tg('group.periodSection')}</Divider>
        <Row gutter={16}>
          <Col xs={24} md={8}>
            <Form.Item name="periodStartDay" label={tg('field.periodStartDay')} extra={tg('field.periodStartDayHint')} rules={[{ required: true }]}>
              <InputNumber min={1} max={28} precision={0} disabled={group?.structureLocked} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="attendanceCutoffDay" label={tg('field.attendanceCutoffDay')} extra={tg('field.cutoffHint')}>
              <InputNumber min={1} max={31} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="otCutoffDay" label={tg('field.otCutoffDay')} extra={tg('field.cutoffHint')}>
              <InputNumber min={1} max={31} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={8}>
            <Form.Item name="payDay" label={tg('field.payDay')} extra={tg('field.payDayHint')} rules={[{ required: true, message: tg('field.payDayRequired') }]}>
              <InputNumber min={1} max={31} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={16}>
            <Form.Item name="payDayMonthOffset" label={tg('field.payDayMonthOffset')}>
              <Radio.Group
                options={[
                  { value: 0, label: tg('field.offsetSameMonth') },
                  { value: 1, label: tg('field.offsetNextMonth') },
                ]}
              />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="attCloseOffsetWd" label={tg('field.attCloseOffsetWd')} extra={tg('field.offsetHint')} rules={[{ required: true }]}>
              <InputNumber min={0} max={30} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item
              name="approvalOffsetWd"
              label={tg('field.approvalOffsetWd')}
              extra={tg('field.offsetHint')}
              dependencies={['attCloseOffsetWd']}
              rules={[
                { required: true },
                ({ getFieldValue }) => ({
                  validator: (_, v?: number) =>
                    v == null || v > (getFieldValue('attCloseOffsetWd') as number) ? Promise.resolve() : Promise.reject(new Error(tg('field.approvalAfterClose'))),
                }),
              ]}
            >
              <InputNumber min={1} max={30} precision={0} style={{ width: '100%' }} />
            </Form.Item>
          </Col>
        </Row>

        <Divider orientation="left">{tg('group.stdDaySection')}</Divider>
        {editing ? (
          <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tg('group.stdDayEditHint')} />
        ) : (
          <Row gutter={16}>
            <Col xs={24} md={14}>
              <Form.Item name="stdDayMethod" label={tg('field.stdDayMethod')}>
                <Select options={STD_DAY_METHODS.map((m) => ({ value: m, label: tg(`stdDayMethod.${m}`) }))} />
              </Form.Item>
            </Col>
            {method && METHODS_WITH_VALUE.includes(method) ? (
              <Col xs={24} md={10}>
                <Form.Item name="stdDayValue" label={tg(method === 'FIXED_HOURS' ? 'field.stdHours' : 'field.stdDays')} rules={[{ required: true, message: tg('field.stdValueRequired') }]}>
                  <InputNumber min={0.5} max={method === 'FIXED_HOURS' ? 744 : 31} step={0.5} style={{ width: '100%' }} />
                </Form.Item>
              </Col>
            ) : null}
          </Row>
        )}

        <Divider orientation="left">{tg('group.otherSection')}</Divider>
        <Row gutter={16}>
          <Col xs={24}>
            <Form.Item name="payerBankAccountId" label={tg('field.payerBankAccount')}>
              <BankAccountSelect legalEntityId={legalEntityId} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="approvalFlowCode" label={tg('field.approvalFlowCode')} rules={[{ max: 80 }, { pattern: /^\S*$/, message: tg('field.noSpaces') }]}>
              <Input style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </Col>
          <Col xs={24} md={12}>
            <Form.Item name="payslipTemplateCode" label={tg('field.payslipTemplateCode')} rules={[{ max: 80 }]}>
              <Input style={{ fontFamily: 'monospace' }} />
            </Form.Item>
          </Col>
          <Col xs={24}>
            <Form.Item name="confidential" valuePropName="checked" extra={tg('field.confidentialHint')}>
              <Checkbox>{tg('field.confidential')}</Checkbox>
            </Form.Item>
          </Col>
          {editing ? (
            <Col xs={24} md={12}>
              <Form.Item name="status" label={t('field.status')}>
                <Select options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))} />
              </Form.Item>
            </Col>
          ) : null}
        </Row>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ std-day method

interface MethodValues {
  stdDayMethod: StdDayMethod;
  stdDayValue?: number | null;
  effectiveFrom: Dayjs;
}

/** US-PAY-020: a new standard-day method from a date; periods from that date (not used by a run) take it. */
export function StdDayMethodDrawer({ group, onClose }: { group: PayGroup; onClose: () => void }) {
  const { t: tg } = useTranslation(GROUPS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<MethodValues>();
  const change = useChangeStdDayMethod(group.id);
  const method = Form.useWatch('stdDayMethod', form);

  const submit = async () => {
    let v: MethodValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const r = await change.mutateAsync({
        stdDayMethod: v.stdDayMethod,
        stdDayValue: METHODS_WITH_VALUE.includes(v.stdDayMethod) ? (v.stdDayValue ?? null) : null,
        effectiveFrom: iso(v.effectiveFrom) as string,
        version: group.version,
      });
      fb.saved(tg('method.changed', { count: r.periodIds.length }));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} title={tg('method.title', { code: group.code })} onSubmit={() => void submit()} submitting={change.isPending} error={change.error}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tg('method.hint')} />
      <Form<MethodValues>
        form={form}
        layout="vertical"
        initialValues={{ stdDayMethod: group.stdDayMethod, stdDayValue: group.stdDayValue ?? null, effectiveFrom: dayjs().add(1, 'month').date(group.periodStartDay) }}
      >
        <Form.Item name="stdDayMethod" label={tg('field.stdDayMethod')}>
          <Select options={STD_DAY_METHODS.map((m) => ({ value: m, label: tg(`stdDayMethod.${m}`) }))} />
        </Form.Item>
        {method && METHODS_WITH_VALUE.includes(method) ? (
          <Form.Item name="stdDayValue" label={tg(method === 'FIXED_HOURS' ? 'field.stdHours' : 'field.stdDays')} rules={[{ required: true, message: tg('field.stdValueRequired') }]}>
            <InputNumber min={0.5} max={method === 'FIXED_HOURS' ? 744 : 31} step={0.5} style={{ width: '100%' }} />
          </Form.Item>
        ) : null}
        <Form.Item name="effectiveFrom" label={tg('method.effectiveFrom')} extra={tg('method.effectiveFromHint')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ rules

interface RuleValues {
  legalEntityId: UUID;
  payGroupId: UUID;
  workerCategoryCode?: string;
  employeeCategoryCode?: string;
  locationId?: UUID | null;
  priority: number;
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  status: 'ACTIVE' | 'INACTIVE';
}

/** BR-PAY-085: an employment gets the group of the matching rule with the lowest priority number. */
export function RuleDrawer({ rule, onClose }: { rule?: AssignmentRule; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<RuleValues>();
  const save = useSaveRule();
  const legalEntityId = Form.useWatch('legalEntityId', form);
  const editing = !!rule;

  const submit = async () => {
    let v: RuleValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        id: rule?.id,
        body: {
          payGroupId: v.payGroupId,
          workerCategoryCode: clean(v.workerCategoryCode)?.toUpperCase() ?? null,
          employeeCategoryCode: v.employeeCategoryCode ?? null,
          locationId: v.locationId ?? null,
          priority: v.priority,
          validFrom: iso(v.validFrom) as string,
          validTo: toExclusiveEnd(v.lastDay),
          status: editing ? v.status : null,
          version: rule?.version ?? null,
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
    <FormDrawer open onClose={onClose} title={editing ? tg('rule.editTitle') : tg('rule.create')} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
      <Form<RuleValues>
        form={form}
        layout="vertical"
        initialValues={
          rule
            ? {
                ...rule,
                workerCategoryCode: rule.workerCategoryCode ?? undefined,
                employeeCategoryCode: rule.employeeCategoryCode ?? undefined,
                validFrom: dayjs(rule.validFrom),
                lastDay: fromExclusiveEnd(rule.validTo),
              }
            : { priority: 100, validFrom: dayjs().startOf('month'), status: 'ACTIVE' }
        }
      >
        <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={[{ required: true, message: tp('common.legalEntityRequired') }]}>
          <LegalEntitySelect
            disabled={editing}
            onChange={() => {
              form.setFieldValue('payGroupId', undefined);
              form.setFieldValue('locationId', undefined);
            }}
          />
        </Form.Item>
        <Form.Item name="payGroupId" label={tg('field.payGroup')} rules={[{ required: true, message: tg('rule.groupRequired') }]}>
          <PayGroupSelect legalEntityId={legalEntityId} disabled={!legalEntityId} />
        </Form.Item>
        <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tg('rule.criteriaHint')} />
        <Form.Item name="employeeCategoryCode" label={tg('field.employeeCategory')}>
          <EmployeeCategorySelect />
        </Form.Item>
        <Form.Item name="workerCategoryCode" label={tg('field.workerCategory')} rules={[{ max: 40 }]}>
          <Input style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="locationId" label={t('field.location')}>
          <LocationSelect legalEntityId={legalEntityId} />
        </Form.Item>
        <Form.Item name="priority" label={tg('field.priority')} extra={tg('field.priorityHint')} rules={[{ required: true }]}>
          <InputNumber min={0} max={32767} precision={0} style={{ width: '100%' }} />
        </Form.Item>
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
        {editing ? (
          <Form.Item name="status" label={t('field.status')}>
            <Select options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))} />
          </Form.Item>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

// ------------------------------------------------------------------------------------------------ manual assignment

interface AssignValues {
  employmentId: UUID;
  payGroupId: UUID;
  validFrom: Dayjs;
  lastDay?: Dayjs | null;
  reasonCode: string;
}

/** A MANUAL assignment (overrides the rules; a reason is mandatory). */
export function AssignDrawer({
  employmentId,
  legalEntityId,
  onClose,
}: {
  employmentId?: UUID;
  legalEntityId?: UUID | null;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { t: tg } = useTranslation(GROUPS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AssignValues>();
  const assign = useAssign();

  const submit = async () => {
    let v: AssignValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await assign.mutateAsync({
        employmentId: v.employmentId,
        payGroupId: v.payGroupId,
        validFrom: iso(v.validFrom) as string,
        validTo: toExclusiveEnd(v.lastDay),
        reasonCode: v.reasonCode.trim().toUpperCase(),
      });
      fb.done(tg('assign.done'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} title={tg('assign.title')} onSubmit={() => void submit()} submitting={assign.isPending} error={assign.error}>
      <Form<AssignValues> form={form} layout="vertical" initialValues={{ employmentId, validFrom: dayjs().startOf('month') }}>
        <Form.Item name="employmentId" label={tg('field.employee')} rules={[{ required: true, message: tg('assign.employeeRequired') }]}>
          <EmployeeSelect legalEntityId={legalEntityId} disabled={!!employmentId} />
        </Form.Item>
        <Form.Item name="payGroupId" label={tg('field.payGroup')} rules={[{ required: true, message: tg('rule.groupRequired') }]}>
          <PayGroupSelect legalEntityId={legalEntityId} />
        </Form.Item>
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
        <Form.Item
          name="reasonCode"
          label={tg('field.reasonCode')}
          extra={tg('assign.reasonHint')}
          rules={[{ required: true, whitespace: true, message: tg('assign.reasonRequired') }, { max: 40 }]}
        >
          <Input style={{ fontFamily: 'monospace' }} placeholder="TRANSFER" />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
