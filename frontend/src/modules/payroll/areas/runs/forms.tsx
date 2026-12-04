import { useState } from 'react';
import { Alert, DatePicker, Form, Input, Modal, Select, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { EmployeeCategorySelect, EmployeeSelect, iso, PAY_NS, PayComponentSelect, PayGroupPicker, PayPeriodSelect } from '../../common';
import { PIT_MONTH_MODES, POPULATION_TYPES, RUN_SUBTYPES, RUN_TYPES, type PopulationBody, type Run } from './api';
import { useCreateRun, useRunActions } from './queries';
import { RUNS_NS } from './i18n';

interface CreateValues {
  payGroupId: UUID;
  payPeriodId: UUID;
  runType: string;
  subtypeCode?: string;
  pitMonthMode?: string;
  employmentIds?: UUID[];
  employeeCategoryCodes?: string[];
  components?: string[];
}

/** Final-settlement runs are opened from the settlement itself (they need it). */
const CREATABLE = RUN_TYPES.filter((t) => t !== 'FINAL_SETTLEMENT');

export function CreateRunDrawer({
  initial,
  onClose,
  onCreated,
}: {
  /** With `finalSettlementId` (from the settlement page) the drawer creates that settlement's FINAL_SETTLEMENT run. */
  initial: { payGroupId?: UUID; payPeriodId?: UUID; finalSettlementId?: UUID };
  onClose: () => void;
  onCreated: (run: Run) => void;
}) {
  const { t: tr } = useTranslation(RUNS_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<CreateValues>();
  const create = useCreateRun();
  const settlement = initial.finalSettlementId;
  const types = settlement ? ['FINAL_SETTLEMENT'] : CREATABLE;
  const payGroupId = Form.useWatch('payGroupId', form);
  const runType = Form.useWatch('runType', form) ?? types[0];
  const subtypes = RUN_SUBTYPES[runType] ?? [];
  const chooses = POPULATION_TYPES.includes(runType);

  const submit = async () => {
    let v: CreateValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const population =
      chooses && ((v.employmentIds?.length ?? 0) > 0 || (v.employeeCategoryCodes?.length ?? 0) > 0)
        ? { employmentIds: v.employmentIds ?? null, employeeCategoryCodes: v.employeeCategoryCodes ?? null }
        : null;
    try {
      const run = await create.mutateAsync({
        payGroupId: v.payGroupId,
        payPeriodId: v.payPeriodId,
        runType: v.runType,
        subtypeCode: v.subtypeCode ?? null,
        pitMonthMode: v.pitMonthMode ?? null,
        finalSettlementId: settlement ?? null,
        population,
        components: chooses && v.components?.length ? v.components : null,
      });
      fb.created();
      onCreated(run);
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} width={640} title={tr('create.title')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<CreateValues>
        form={form}
        layout="vertical"
        initialValues={{ payGroupId: initial.payGroupId, payPeriodId: initial.payPeriodId, runType: types[0] }}
        onValuesChange={(c: Partial<CreateValues>) => {
          if ('payGroupId' in c) form.setFieldValue('payPeriodId', undefined);
          if ('runType' in c) form.setFieldValue('subtypeCode', undefined);
        }}
      >
        <Form.Item name="payGroupId" label={tp('period.payGroup')} rules={[{ required: true, message: tr('create.payGroupRequired') }]}>
          <PayGroupPicker />
        </Form.Item>
        <Form.Item name="payPeriodId" label={tp('period.period')} rules={[{ required: true, message: tr('create.periodRequired') }]}>
          <PayPeriodSelect payGroupId={payGroupId} />
        </Form.Item>
        <Form.Item name="runType" label={tr('field.runType')} extra={tr(`create.typeHint.${runType}`, { defaultValue: '' })}>
          <Select disabled={!!settlement} options={types.map((r) => ({ value: r, label: tp(`runType.${r}`) }))} />
        </Form.Item>
        {subtypes.length > 0 ? (
          <Form.Item name="subtypeCode" label={tr('field.subtype')}>
            <Select allowClear options={subtypes.map((s) => ({ value: s, label: tr(`subtype.${s}`) }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="pitMonthMode" label={tr('field.pitMonthMode')} extra={tr('create.pitMonthModeHint')}>
          <Select allowClear options={PIT_MONTH_MODES.map((m) => ({ value: m, label: tr(`pitMonthMode.${m}`) }))} />
        </Form.Item>
        {chooses ? (
          <>
            <Typography.Title level={5}>{tr('population.title')}</Typography.Title>
            <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tr('population.hint')} />
            <Form.Item name="employmentIds" label={tr('population.employees')}>
              <EmployeeSelect mode="multiple" />
            </Form.Item>
            <Form.Item name="employeeCategoryCodes" label={tr('population.employeeCategories')}>
              <EmployeeCategorySelect mode="multiple" />
            </Form.Item>
            <Form.Item name="components" label={tr('population.components')} extra={tr('population.componentsHint')}>
              <PayComponentSelect mode="multiple" valueKind="code" />
            </Form.Item>
          </>
        ) : null}
      </Form>
    </FormDrawer>
  );
}

/** A reason (cancel, unlock request, hold release): required unless `optional`. */
export function ReasonModal({
  title,
  description,
  optional,
  danger,
  onSubmit,
  onClose,
}: {
  title: string;
  description?: string;
  optional?: boolean;
  danger?: boolean;
  onSubmit: (reason: string) => Promise<unknown>;
  onClose: () => void;
}) {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const [form] = Form.useForm<{ reason: string }>();
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<unknown>(null);

  const ok = async () => {
    let v: { reason: string };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    setBusy(true);
    setError(null);
    try {
      await onSubmit((v.reason ?? '').trim());
      onClose();
    } catch (e) {
      setError(e);
    } finally {
      setBusy(false);
    }
  };

  return (
    <Modal open title={title} onCancel={onClose} onOk={() => void ok()} confirmLoading={busy} okText={t('action.confirm')} okButtonProps={{ danger }}>
      {description ? <Typography.Paragraph>{description}</Typography.Paragraph> : null}
      {error ? <ProblemAlert error={error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical">
        <Form.Item name="reason" label={tr('field.reason')} rules={optional ? [{ max: 1000 }] : [{ required: true, whitespace: true, message: tr('reasonRequired') }, { max: 1000 }]}>
          <Input.TextArea rows={3} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

export function PaidModal({ run, onClose }: { run: Run; onClose: () => void }) {
  const { t } = useTranslation();
  const { t: tr } = useTranslation(RUNS_NS);
  const fb = useFeedback();
  const actions = useRunActions(run.id);
  const [form] = Form.useForm<{ paidOn: Dayjs }>();

  const ok = async () => {
    let v: { paidOn: Dayjs };
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await actions.paid.mutateAsync(iso(v.paidOn) as string);
      fb.done(tr('action.paidDone'));
      onClose();
    } catch {
      // shown in the modal
    }
  };

  return (
    <Modal open title={tr('action.paid')} onCancel={onClose} onOk={() => void ok()} confirmLoading={actions.paid.isPending} okText={t('action.confirm')}>
      {actions.paid.error ? <ProblemAlert error={actions.paid.error} style={{ marginBottom: 12 }} /> : null}
      <Form form={form} layout="vertical" initialValues={{ paidOn: run.paymentDate ? dayjs(run.paymentDate) : dayjs() }}>
        <Form.Item name="paidOn" label={tr('field.paidOn')} rules={[{ required: true }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}

interface PopulationValues {
  employmentIds?: UUID[];
  employeeNos?: string;
  employeeCategoryCodes?: string[];
  workerCategoryCodes?: string;
  components?: string[];
}

const list = (s?: string) =>
  (s ?? '')
    .split(/[\s,;]+/)
    .map((x) => x.trim().toUpperCase())
    .filter(Boolean);

/** Chooses the employees and components of an off-cycle / bonus / correction run (US-PAY-084). */
export function PopulationDrawer({ run, onClose }: { run: Run; onClose: () => void }) {
  const { t: tr } = useTranslation(RUNS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<PopulationValues>();
  const actions = useRunActions(run.id);
  const [unknown, setUnknown] = useState<string[]>([]);
  const p = (run.population ?? {}) as Record<string, string[] | undefined>;

  const submit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    const body: PopulationBody = {
      employmentIds: v.employmentIds?.length ? v.employmentIds : null,
      employeeNos: list(v.employeeNos).length ? list(v.employeeNos) : null,
      employeeCategoryCodes: v.employeeCategoryCodes?.length ? v.employeeCategoryCodes : null,
      workerCategoryCodes: list(v.workerCategoryCodes).length ? list(v.workerCategoryCodes) : null,
      orgUnitIds: (p.orgUnitIds as UUID[] | undefined) ?? null,
      components: v.components?.length ? v.components : null,
    };
    try {
      const res = await actions.population.mutateAsync(body);
      if (res.unknownEmployeeNos.length > 0) {
        setUnknown(res.unknownEmployeeNos);
        return;
      }
      fb.saved();
      onClose();
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} width={640} title={tr('population.title')} onSubmit={() => void submit()} submitting={actions.population.isPending} error={actions.population.error}>
      <Alert type="info" showIcon style={{ marginBottom: 12 }} message={tr('population.hint')} />
      {unknown.length > 0 ? (
        <Alert type="warning" showIcon style={{ marginBottom: 12 }} message={tr('population.unknown', { count: unknown.length })} description={unknown.join(', ')} />
      ) : null}
      <Form<PopulationValues>
        form={form}
        layout="vertical"
        initialValues={{
          employmentIds: p.employmentIds ?? [],
          employeeNos: (p.employeeNos ?? []).join(', '),
          employeeCategoryCodes: p.employeeCategoryCodes ?? [],
          workerCategoryCodes: (p.workerCategoryCodes ?? []).join(', '),
          components: run.enabledComponents ?? [],
        }}
      >
        <Form.Item name="employmentIds" label={tr('population.employees')}>
          <EmployeeSelect mode="multiple" legalEntityId={run.legalEntityId} />
        </Form.Item>
        <Form.Item name="employeeNos" label={tr('population.employeeNos')} extra={tr('population.employeeNosHint')}>
          <Input.TextArea rows={3} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="employeeCategoryCodes" label={tr('population.employeeCategories')}>
          <EmployeeCategorySelect mode="multiple" />
        </Form.Item>
        <Form.Item name="workerCategoryCodes" label={tr('population.workerCategories')}>
          <Input style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="components" label={tr('population.components')} extra={tr('population.componentsHint')}>
          <PayComponentSelect mode="multiple" valueKind="code" />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
