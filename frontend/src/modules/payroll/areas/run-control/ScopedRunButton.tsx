import { useState } from 'react';
import { Alert, Button, Form, Input, Radio, Select } from 'antd';
import { ExperimentOutlined } from '@ant-design/icons';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { FormDrawer, useFeedback } from '@/shared/components';
import { EmployeeSelect, PAY_NS, PayGroupPicker, PayPeriodSelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import type { Run } from '../runs/api';
import { RUN_MODES, SCOPED_RUN_TYPES } from './api';
import { useCreateScopedRun } from './queries';
import { RUN_CONTROL_NS } from './i18n';

interface Values {
  payGroupId: UUID;
  payPeriodId: UUID;
  runType: string;
  mode: string;
  employmentIds?: UUID[];
  note?: string;
}

/** BR-PAY-073: create a run for a subset, one employee or as a simulation (Dev2 pay-p2). */
export function ScopedRunButton({ onCreated }: { onCreated: (run: Run) => void }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const [open, setOpen] = useState(false);
  return (
    <PermissionGate anyOf={P.RUN_UPDATE}>
      <Button icon={<ExperimentOutlined />} onClick={() => setOpen(true)}>
        {t('scope.create')}
      </Button>
      {open ? (
        <ScopedRunDrawer
          onClose={() => setOpen(false)}
          onCreated={(r) => {
            setOpen(false);
            onCreated(r);
          }}
        />
      ) : null}
    </PermissionGate>
  );
}

export function ScopedRunDrawer({ onClose, onCreated }: { onClose: () => void; onCreated: (run: Run) => void }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const { t: tp } = useTranslation(PAY_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const create = useCreateScopedRun();
  const payGroupId = Form.useWatch('payGroupId', form);
  const mode = Form.useWatch('mode', form) ?? 'SIMULATION';

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const ids = v.employmentIds ?? [];
    try {
      const r = await create.mutateAsync({
        payGroupId: v.payGroupId,
        payPeriodId: v.payPeriodId,
        runType: v.runType,
        mode: v.mode,
        population: ids.length ? { employmentIds: ids } : null,
        note: v.note?.trim() || null,
      });
      fb.created();
      onCreated(r.run);
    } catch {
      // shown by the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} width={600} title={t('scope.createTitle')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<Values>
        form={form}
        layout="vertical"
        initialValues={{ runType: 'REGULAR', mode: 'SIMULATION' }}
        onValuesChange={(c: Partial<Values>) => {
          if ('payGroupId' in c) form.setFieldValue('payPeriodId', undefined);
        }}
      >
        <Form.Item name="payGroupId" label={t('scope.payGroup')} rules={[{ required: true, message: t('scope.required') }]}>
          <PayGroupPicker />
        </Form.Item>
        <Form.Item name="payPeriodId" label={t('scope.period')} rules={[{ required: true, message: t('scope.required') }]}>
          <PayPeriodSelect payGroupId={payGroupId} />
        </Form.Item>
        <Form.Item name="runType" label={t('scope.runType')}>
          <Select options={SCOPED_RUN_TYPES.map((r) => ({ value: r, label: tp(`runType.${r}`) }))} />
        </Form.Item>
        <Form.Item name="mode" label={t('scope.modeField')}>
          <Radio.Group options={RUN_MODES.map((m) => ({ value: m, label: t(`scope.mode.${m}`) }))} />
        </Form.Item>
        {mode === 'SIMULATION' ? <Alert type="info" showIcon style={{ marginBottom: 12 }} message={t('scope.simulationHint')} /> : null}
        <Form.Item name="employmentIds" label={t('scope.employees')} extra={t('scope.employeesHint')}>
          <EmployeeSelect mode="multiple" />
        </Form.Item>
        <Form.Item name="note" label={t('scope.note')}>
          <Input maxLength={500} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
