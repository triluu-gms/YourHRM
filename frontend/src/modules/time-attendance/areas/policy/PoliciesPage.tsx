import { useEffect, useState } from 'react';
import { Button, DatePicker, Form, Input, Modal, Select, Space, Tabs, Tag, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, ProblemAlert, UnknownRef, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, ISO_DATE } from '@/shared/format';
import { EmployeeLabel, EmployeeSelect, legalEntityLabel, LegalEntitySelect, OrgUnitSelect, useLegalEntities } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import {
  POLICY_KINDS,
  RULE_TEMPLATES,
  TARGET_TYPES,
  type PolicyAssignmentRow,
  type PolicyKind,
  type PolicySetRow,
  type TargetType,
} from './api';
import { useAssignPolicy, useEndAssignment, usePolicyAssignments, usePolicySets, useSavePolicySet } from './queries';
import { POLICY_NS as NS } from './i18n';
import { OtAgreementsTab } from './OtAgreementsTab';

function LegalEntityName({ id }: { id?: UUID | null }) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  if (!id) return null;
  const le = q.data?.find((x) => x.id === id);
  return <>{le ? legalEntityLabel(le, i18n.language) : q.isPending ? null : <UnknownRef />}</>;
}

/** The target of an assignment, e.g. "Legal entity: LE01 – Công ty A". */
function TargetLabel({ row }: { row: PolicyAssignmentRow }) {
  const { t } = useTranslation(NS);
  return (
    <Space size={4} wrap>
      <Tag>{t(`target.${row.targetType}`)}</Tag>
      {row.employmentId ? <EmployeeLabel id={row.employmentId} /> : null}
      {row.employeeGroup ? <Typography.Text code>{row.employeeGroup}</Typography.Text> : null}
      {row.legalEntityId ? <LegalEntityName id={row.legalEntityId} /> : null}
    </Space>
  );
}

/**
 * `/attendance/policies`: T&amp;A policy sets (tolerance BR-ATT-034, overtime detection 043, TOIL 050) and their
 * effective-dated assignment by target with precedence (BR-ATT-083).
 */
export function PoliciesPage() {
  const { t } = useTranslation(NS);
  const [kind, setKind] = useState<PolicyKind | undefined>();
  const [tab, setTab] = useState('sets');

  return (
    <div>
      <PageHeader title={t('title')} subTitle={t('subTitle')}>
        <Select<PolicyKind>
          allowClear
          aria-label={t('field.kind')}
          placeholder={t('allKinds')}
          style={{ width: 280 }}
          value={kind}
          onChange={setKind}
          options={POLICY_KINDS.map((k) => ({ value: k, label: t(`kind.${k}`) }))}
        />
      </PageHeader>
      <Tabs
        activeKey={tab}
        onChange={setTab}
        items={[
          { key: 'sets', label: t('tab.sets'), children: <SetsTab kind={kind} /> },
          { key: 'assignments', label: t('tab.assignments'), children: <AssignmentsTab kind={kind} /> },
          // Dev3 ta-p2-r2 (D-ta-dev3-04): collective overtime agreements (condition of AUTO overtime detection)
          { key: 'agreements', label: t('tab.agreements'), children: <OtAgreementsTab /> },
        ]}
      />
    </div>
  );
}

// ================================================================================================== sets

function SetsTab({ kind }: { kind?: PolicyKind }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const q = usePolicySets(kind);
  const [editing, setEditing] = useState<PolicySetRow | 'new' | null>(null);
  return (
    <>
      <PermissionGate anyOf={P.POLICY_UPDATE}>
        <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setEditing('new')}>
          {t('createSet')}
        </Button>
      </PermissionGate>
      <DataTable<PolicySetRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.code'), dataIndex: 'code', key: 'code' },
          { title: t('field.nameVi'), dataIndex: 'nameVi', key: 'nameVi' },
          { title: t('field.kind'), key: 'kind', render: (_, r) => t(`kind.${r.kind}`) },
          {
            title: t('field.rules'),
            key: 'rules',
            render: (_, r) => <Typography.Text code style={{ fontSize: 12 }}>{JSON.stringify(r.rules)}</Typography.Text>,
          },
          {
            title: t('field.status'),
            key: 'status',
            render: (_, r) => <Tag color={r.status === 'ACTIVE' ? 'green' : 'default'}>{t(`status.${r.status}`)}</Tag>,
          },
          {
            title: tc('field.actions'),
            key: 'actions',
            render: (_, r) => (
              <PermissionGate anyOf={P.POLICY_UPDATE}>
                <Button size="small" onClick={() => setEditing(r)}>
                  {tc('action.edit')}
                </Button>
              </PermissionGate>
            ),
          },
        ]}
      />
      <SetDrawer key={editing === 'new' ? 'new' : (editing?.id ?? 'none')} row={editing} defaultKind={kind} onClose={() => setEditing(null)} />
    </>
  );
}

interface SetForm {
  policyKind: PolicyKind;
  code: string;
  nameVi: string;
  nameEn?: string;
  rules: string;
  status: 'ACTIVE' | 'INACTIVE';
}

function SetDrawer({ row, defaultKind, onClose }: { row: PolicySetRow | 'new' | null; defaultKind?: PolicyKind; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<SetForm>();
  const save = useSavePolicySet();
  const existing = row && row !== 'new' ? row : null;

  useEffect(() => {
    if (!row) return;
    const k = existing?.kind ?? defaultKind ?? 'TOLERANCE';
    form.setFieldsValue({
      policyKind: k,
      code: existing?.code ?? '',
      nameVi: existing?.nameVi ?? '',
      nameEn: existing?.nameEn ?? '',
      rules: JSON.stringify(existing?.rules ?? RULE_TEMPLATES[k], null, 2),
      status: existing?.status ?? 'ACTIVE',
    });
  }, [row, existing, defaultKind, form]);

  const submit = async () => {
    let v: SetForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await save.mutateAsync({
        id: existing?.id,
        body: {
          policyKind: v.policyKind,
          code: v.code,
          nameVi: v.nameVi,
          nameEn: v.nameEn || null,
          rules: JSON.parse(v.rules) as Record<string, unknown>,
          status: v.status,
          version: existing?.version,
        },
      });
      if (existing) fb.saved();
      else fb.created();
      onClose();
    } catch {
      // shown by the drawer's problem alert
    }
  };

  const required = { required: true, message: t('required') };
  return (
    <FormDrawer
      open={!!row}
      onClose={onClose}
      title={existing ? t('editSet') : t('createSet')}
      onSubmit={() => void submit()}
      submitting={save.isPending}
      error={save.error}
      width={640}
    >
      <Form form={form} layout="vertical">
        <Form.Item name="policyKind" label={t('field.kind')} rules={[required]}>
          <Select<PolicyKind>
            disabled={!!existing}
            options={POLICY_KINDS.map((k) => ({ value: k, label: t(`kind.${k}`) }))}
            onChange={(k) => form.setFieldValue('rules', JSON.stringify(RULE_TEMPLATES[k], null, 2))}
          />
        </Form.Item>
        <Form.Item name="code" label={t('field.code')} rules={[required]}>
          <Input disabled={!!existing} />
        </Form.Item>
        <Form.Item name="nameVi" label={t('field.nameVi')} rules={[required]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('field.nameEn')}>
          <Input />
        </Form.Item>
        <Form.Item
          name="rules"
          label={t('field.rules')}
          extra={t('rulesHint')}
          rules={[
            required,
            {
              validator: (_, value: string) => {
                try {
                  const parsed: unknown = JSON.parse(value);
                  return parsed && typeof parsed === 'object' && !Array.isArray(parsed)
                    ? Promise.resolve()
                    : Promise.reject(new Error(t('rulesInvalidJson')));
                } catch {
                  return Promise.reject(new Error(t('rulesInvalidJson')));
                }
              },
            },
          ]}
        >
          <Input.TextArea rows={10} style={{ fontFamily: 'monospace' }} />
        </Form.Item>
        <Form.Item name="status" label={t('field.status')}>
          <Select options={(['ACTIVE', 'INACTIVE'] as const).map((s) => ({ value: s, label: t(`status.${s}`) }))} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

// =========================================================================================== assignments

function AssignmentsTab({ kind }: { kind?: PolicyKind }) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const q = usePolicyAssignments(kind);
  const [assigning, setAssigning] = useState(false);
  const [ending, setEnding] = useState<PolicyAssignmentRow | null>(null);
  return (
    <>
      <PermissionGate anyOf={P.POLICY_UPDATE}>
        <Button type="primary" style={{ marginBottom: 12 }} onClick={() => setAssigning(true)}>
          {t('assign')}
        </Button>
      </PermissionGate>
      <DataTable<PolicyAssignmentRow>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        columns={[
          { title: t('field.kind'), key: 'kind', render: (_, r) => t(`kind.${r.kind}`) },
          { title: t('field.set'), dataIndex: 'policySetCode', key: 'set' },
          { title: t('field.target'), key: 'target', render: (_, r) => <TargetLabel row={r} /> },
          { title: t('field.validFrom'), key: 'from', render: (_, r) => formatDate(r.validFrom) },
          { title: t('field.validTo'), key: 'to', render: (_, r) => (r.validTo ? formatDate(r.validTo) : t('openEnded')) },
          {
            title: tc('field.actions'),
            key: 'actions',
            render: (_, r) =>
              r.validTo ? null : (
                <PermissionGate anyOf={P.POLICY_UPDATE}>
                  <Button size="small" onClick={() => setEnding(r)}>
                    {t('end')}
                  </Button>
                </PermissionGate>
              ),
          },
        ]}
      />
      <AssignDrawer open={assigning} defaultKind={kind} onClose={() => setAssigning(false)} />
      <EndModal key={ending?.id ?? 'none'} row={ending} onClose={() => setEnding(null)} />
    </>
  );
}

interface AssignForm {
  policyKind: PolicyKind;
  policySetId: UUID;
  targetType: TargetType;
  legalEntityId?: UUID;
  orgUnitId?: UUID;
  employeeGroup?: string;
  employmentId?: UUID;
  validFrom: Dayjs;
  validTo?: Dayjs | null;
  note?: string;
}

function AssignDrawer({ open, defaultKind, onClose }: { open: boolean; defaultKind?: PolicyKind; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const [form] = Form.useForm<AssignForm>();
  const assign = useAssignPolicy();
  const kind = Form.useWatch('policyKind', form);
  const targetType = Form.useWatch('targetType', form);
  const legalEntityId = Form.useWatch('legalEntityId', form);
  const sets = usePolicySets(kind);

  useEffect(() => {
    if (open) {
      form.resetFields();
      form.setFieldsValue({ policyKind: defaultKind ?? 'TOLERANCE', targetType: 'LEGAL_ENTITY', validFrom: dayjs() });
    }
  }, [open, defaultKind, form]);

  const submit = async () => {
    let v: AssignForm;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await assign.mutateAsync({
        policyKind: v.policyKind,
        policySetId: v.policySetId,
        targetType: v.targetType,
        legalEntityId: v.legalEntityId ?? null,
        orgUnitId: v.orgUnitId ?? null,
        employeeGroup: v.employeeGroup || null,
        employmentId: v.employmentId ?? null,
        validFrom: v.validFrom.format(ISO_DATE),
        validTo: v.validTo ? v.validTo.format(ISO_DATE) : null,
        note: v.note || null,
      });
      fb.created();
      onClose();
    } catch {
      // shown by the drawer's problem alert
    }
  };

  const required = { required: true, message: t('required') };
  const needsLe = targetType === 'LEGAL_ENTITY';
  const optionalLe = targetType === 'EMPLOYEE_GROUP' || targetType === 'ORG_UNIT';
  return (
    <FormDrawer open={open} onClose={onClose} title={t('assign')} onSubmit={() => void submit()} submitting={assign.isPending} error={assign.error}>
      <Form form={form} layout="vertical">
        <Form.Item name="policyKind" label={t('field.kind')} rules={[required]}>
          <Select<PolicyKind>
            options={POLICY_KINDS.map((k) => ({ value: k, label: t(`kind.${k}`) }))}
            onChange={() => form.setFieldValue('policySetId', undefined)}
          />
        </Form.Item>
        <Form.Item name="policySetId" label={t('field.set')} rules={[required]}>
          <Select<UUID>
            loading={sets.isLoading}
            options={(sets.data ?? [])
              .filter((s) => s.status === 'ACTIVE')
              .map((s) => ({ value: s.id, label: `${s.code} – ${s.nameVi}` }))}
          />
        </Form.Item>
        <Form.Item name="targetType" label={t('field.targetType')} rules={[required]}>
          <Select<TargetType> options={TARGET_TYPES.map((k) => ({ value: k, label: t(`target.${k}`) }))} />
        </Form.Item>
        {needsLe || optionalLe ? (
          <Form.Item name="legalEntityId" label={t('field.legalEntity')} rules={needsLe ? [required] : []}>
            <LegalEntitySelect allowClear />
          </Form.Item>
        ) : null}
        {targetType === 'ORG_UNIT' ? (
          <Form.Item name="orgUnitId" label={t('field.orgUnit')} rules={[required]}>
            <OrgUnitSelect legalEntityId={legalEntityId} />
          </Form.Item>
        ) : null}
        {targetType === 'EMPLOYEE_GROUP' ? (
          <Form.Item name="employeeGroup" label={t('field.employeeGroup')} rules={[required]}>
            <Input />
          </Form.Item>
        ) : null}
        {targetType === 'EMPLOYMENT' ? (
          <Form.Item name="employmentId" label={t('field.employment')} rules={[required]}>
            <EmployeeSelect />
          </Form.Item>
        ) : null}
        <Form.Item name="validFrom" label={t('field.validFrom')} rules={[required]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="validTo" label={t('field.validTo')}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="note" label={t('field.note')}>
          <Input.TextArea rows={2} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function EndModal({ row, onClose }: { row: PolicyAssignmentRow | null; onClose: () => void }) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const end = useEndAssignment();
  const [date, setDate] = useState<Dayjs | null>(dayjs().add(1, 'day'));
  const submit = async () => {
    if (!row || !date) return;
    try {
      await end.mutateAsync({ id: row.id, validTo: date.format(ISO_DATE), version: row.version });
      fb.saved();
      onClose();
    } catch {
      // shown below
    }
  };
  return (
    <Modal open={!!row} title={t('endTitle')} onCancel={onClose} onOk={() => void submit()} confirmLoading={end.isPending}>
      {end.error ? <ProblemAlert error={end.error} style={{ marginBottom: 12 }} /> : null}
      <Form layout="vertical">
        <Form.Item label={t('field.endDate')}>
          <DatePicker format={DATE_FORMAT} value={date} onChange={setDate} style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </Modal>
  );
}
