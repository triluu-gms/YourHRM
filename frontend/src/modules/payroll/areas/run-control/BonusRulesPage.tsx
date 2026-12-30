import { useState } from 'react';
import { Button, Card, Checkbox, DatePicker, Form, Input, InputNumber, Select, Space, Statistic, Tag } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { DataTable, FormDrawer, PageHeader, ProblemAlert, useFeedback } from '@/shared/components';
import { formatMoney } from '@/shared/format';
import { iso, LegalEntityName, LegalEntitySelect, PayComponentSelect, PayGroupPicker, PayPeriodSelect } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import {
  BONUS_BASES,
  BONUS_KINDS,
  LEAVER_POLICIES,
  PRORATIONS,
  type BonusRule,
  type BonusRuleBody,
  type EligibilityRow,
  type EligibilitySummary,
} from './api';
import { useApplyEligibility, useBonusRules, useComputeEligibility, useEligibility, useSaveBonusRule } from './queries';
import { RUN_CONTROL_NS } from './i18n';

/** BR-PAY-070/077 P2 (R2-14): 13th-month / Tết bonus rules, their eligibility list and its application as BONUS inputs. */
export function BonusRulesPage() {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const rules = useBonusRules();
  const [editing, setEditing] = useState<BonusRule | 'new' | null>(null);
  const [selected, setSelected] = useState<BonusRule | null>(null);
  return (
    <div>
      <PageHeader title={t('bonus.title')} subTitle={t('bonus.subTitle')}>
        <PermissionGate anyOf={P.BONUS_RULE_UPDATE}>
          <Button type="primary" icon={<PlusOutlined />} onClick={() => setEditing('new')}>
            {t('bonus.create')}
          </Button>
        </PermissionGate>
      </PageHeader>
      <DataTable<BonusRule>
        rowKey="id"
        data={rules.data ?? []}
        isLoading={rules.isLoading}
        error={rules.error}
        locale={{ emptyText: t('bonus.empty') }}
        onRow={(r) => ({ onClick: () => setSelected(r), style: { cursor: 'pointer' } })}
        columns={[
          { title: t('bonus.field.code'), dataIndex: 'code' },
          { title: t('bonus.field.nameVi'), dataIndex: 'nameVi' },
          { title: t('bonus.field.kind'), dataIndex: 'kind', render: (k: string) => t(`bonus.kind.${k}`) },
          { title: t('bonus.field.basis'), dataIndex: 'basisKind', render: (b: string) => t(`bonus.basisName.${b}`) },
          { title: t('bonus.field.proration'), dataIndex: 'prorationMethod', render: (p: string) => t(`bonus.prorationName.${p}`) },
          { title: t('bonus.field.legalEntity'), dataIndex: 'legalEntityId', render: (id?: UUID | null) => <LegalEntityName id={id} /> },
          { title: t('bonus.field.status'), dataIndex: 'status', render: (s: string) => <Tag color={s === 'ACTIVE' ? 'green' : 'default'}>{s}</Tag> },
          {
            title: '',
            key: 'edit',
            render: (_, r) => (
              <PermissionGate anyOf={P.BONUS_RULE_UPDATE}>
                <Button
                  size="small"
                  onClick={(e) => {
                    e.stopPropagation();
                    setEditing(r);
                  }}
                >
                  {t('bonus.edit')}
                </Button>
              </PermissionGate>
            ),
          },
        ]}
      />
      {selected ? <EligibilityCard key={selected.id} rule={selected} /> : null}
      {editing ? <BonusRuleDrawer rule={editing === 'new' ? null : editing} onClose={() => setEditing(null)} /> : null}
    </div>
  );
}

interface RuleValues {
  code: string;
  nameVi: string;
  nameEn?: string;
  bonusKind: string;
  legalEntityId?: UUID;
  componentCode: string;
  basisKind: string;
  fixedAmount?: number;
  multiplier?: number;
  minServiceMonths?: number;
  leaverPolicy: string;
  prorationMethod: string;
  monthMinDays?: number;
  roundingUnit?: number;
  settlementProrata?: boolean;
  validFrom: Dayjs;
}

function BonusRuleDrawer({ rule, onClose }: { rule: BonusRule | null; onClose: () => void }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<RuleValues>();
  const save = useSaveBonusRule();
  const basis = Form.useWatch('basisKind', form);
  const submit = async () => {
    let v: RuleValues;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const body: BonusRuleBody = {
      code: v.code,
      nameVi: v.nameVi,
      nameEn: v.nameEn ?? null,
      bonusKind: v.bonusKind,
      legalEntityId: v.legalEntityId ?? null,
      componentCode: v.componentCode,
      basisKind: v.basisKind,
      fixedAmount: v.basisKind === 'FIXED_AMOUNT' ? (v.fixedAmount ?? null) : null,
      multiplier: v.multiplier ?? 1,
      minServiceMonths: v.minServiceMonths ?? 0,
      leaverPolicy: v.leaverPolicy,
      prorationMethod: v.prorationMethod,
      monthMinDays: v.monthMinDays ?? 15,
      roundingUnit: v.roundingUnit ?? 1000,
      settlementProrata: !!v.settlementProrata,
      excludedWorkerCategories: rule?.excludedWorkerCategories ?? [],
      excludedContractTypes: rule?.excludedContractTypes ?? [],
      status: rule?.status ?? 'ACTIVE',
      validFrom: iso(v.validFrom) as string,
      validTo: rule?.validTo ?? null,
      version: rule?.version,
    };
    try {
      await save.mutateAsync({ id: rule?.id, body });
      fb.saved(t('bonus.saved'));
      onClose();
    } catch {
      // shown by the drawer
    }
  };
  return (
    <FormDrawer open onClose={onClose} width={640} title={rule ? t('bonus.edit') : t('bonus.create')} onSubmit={() => void submit()} submitting={save.isPending} error={save.error}>
      <Form<RuleValues>
        form={form}
        layout="vertical"
        initialValues={
          rule
            ? { ...rule, bonusKind: rule.kind, legalEntityId: rule.legalEntityId ?? undefined, fixedAmount: rule.fixedAmount ?? undefined, validFrom: dayjs(rule.validFrom) }
            : { bonusKind: 'THIRTEENTH_MONTH', basisKind: 'BASE_SALARY', leaverPolicy: 'EXCLUDED', prorationMethod: 'MONTHS_WORKED', multiplier: 1, minServiceMonths: 0, monthMinDays: 15, roundingUnit: 1000, validFrom: dayjs().startOf('year') }
        }
      >
        <Form.Item name="code" label={t('bonus.field.code')} rules={[{ required: true, pattern: /^[A-Za-z][A-Za-z0-9_]{1,39}$/ }]}>
          <Input disabled={!!rule} />
        </Form.Item>
        <Form.Item name="nameVi" label={t('bonus.field.nameVi')} rules={[{ required: true }]}>
          <Input />
        </Form.Item>
        <Form.Item name="nameEn" label={t('bonus.field.nameEn')}>
          <Input />
        </Form.Item>
        <Form.Item name="bonusKind" label={t('bonus.field.kind')}>
          <Select options={BONUS_KINDS.map((k) => ({ value: k, label: t(`bonus.kind.${k}`) }))} />
        </Form.Item>
        <Form.Item name="legalEntityId" label={t('bonus.field.legalEntity')}>
          <LegalEntitySelect allowClear />
        </Form.Item>
        <Form.Item name="componentCode" label={t('bonus.field.component')} rules={[{ required: true }]}>
          <PayComponentSelect valueKind="code" types={['EARNING']} />
        </Form.Item>
        <Form.Item name="basisKind" label={t('bonus.field.basis')}>
          <Select options={BONUS_BASES.map((b) => ({ value: b, label: t(`bonus.basisName.${b}`) }))} />
        </Form.Item>
        {basis === 'FIXED_AMOUNT' ? (
          <Form.Item name="fixedAmount" label={t('bonus.field.fixedAmount')} rules={[{ required: true }]}>
            <InputNumber min={0} style={{ width: '100%' }} />
          </Form.Item>
        ) : (
          <Form.Item name="multiplier" label={t('bonus.field.multiplier')}>
            <InputNumber min={0} step={0.5} style={{ width: '100%' }} />
          </Form.Item>
        )}
        <Form.Item name="minServiceMonths" label={t('bonus.field.minService')}>
          <InputNumber min={0} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="leaverPolicy" label={t('bonus.field.leaverPolicy')}>
          <Select options={LEAVER_POLICIES.map((l) => ({ value: l, label: t(`bonus.leaver.${l}`) }))} />
        </Form.Item>
        <Form.Item name="prorationMethod" label={t('bonus.field.proration')}>
          <Select options={PRORATIONS.map((p) => ({ value: p, label: t(`bonus.prorationName.${p}`) }))} />
        </Form.Item>
        <Form.Item name="monthMinDays" label={t('bonus.field.monthMinDays')}>
          <InputNumber min={0} max={31} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="roundingUnit" label={t('bonus.field.rounding')}>
          <InputNumber min={1} style={{ width: '100%' }} />
        </Form.Item>
        <Form.Item name="settlementProrata" valuePropName="checked">
          <Checkbox>{t('bonus.field.settlement')}</Checkbox>
        </Form.Item>
        <Form.Item name="validFrom" label={t('bonus.field.validFrom')} rules={[{ required: true }]}>
          <DatePicker style={{ width: '100%' }} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}

function EligibilityCard({ rule }: { rule: BonusRule }) {
  const { t } = useTranslation(RUN_CONTROL_NS);
  const fb = useFeedback();
  const [year, setYear] = useState<number>(dayjs().year());
  const [legalEntityId, setLegalEntityId] = useState<UUID | undefined>(rule.legalEntityId ?? undefined);
  const [payGroupId, setPayGroupId] = useState<UUID | undefined>();
  const [payPeriodId, setPayPeriodId] = useState<UUID | undefined>();
  const list = useEligibility(legalEntityId ? rule.id : null, year, legalEntityId);
  const compute = useComputeEligibility(rule.id);
  const apply = useApplyEligibility(rule.id);
  const data: EligibilitySummary | undefined = list.data;
  return (
    <Card style={{ marginTop: 16 }} title={`${t('bonus.eligibility')} – ${rule.code}`}>
      <Space wrap style={{ marginBottom: 12 }}>
        <InputNumber aria-label={t('bonus.field.year')} min={2000} max={2100} value={year} onChange={(v) => v && setYear(v)} />
        {rule.legalEntityId ? null : (
          <LegalEntitySelect aria-label={t('bonus.field.legalEntity')} placeholder={t('bonus.field.legalEntity')} style={{ width: 260 }} value={legalEntityId} onChange={setLegalEntityId} />
        )}
        <PermissionGate anyOf={P.BONUS_RULE_UPDATE}>
          <Button
            type="primary"
            disabled={!legalEntityId}
            loading={compute.isPending}
            onClick={() =>
              void compute
                .mutateAsync({ year, legalEntityId: legalEntityId ?? null })
                .then((s) => fb.done(t('bonus.computed', { eligible: s.eligible, employees: s.employees })), fb.failed)
            }
          >
            {t('bonus.compute')}
          </Button>
        </PermissionGate>
      </Space>
      {compute.error ? <ProblemAlert error={compute.error} style={{ marginBottom: 12 }} /> : null}
      {data ? (
        <Space size="large" style={{ marginBottom: 12 }}>
          <Statistic title={t('bonus.eligibleCol')} value={`${data.eligible} / ${data.employees}`} />
          <Statistic title={t('bonus.total')} value={formatMoney(data.totalAmount)} />
        </Space>
      ) : null}
      <DataTable<EligibilityRow>
        rowKey="id"
        data={data?.rows ?? []}
        isLoading={list.isLoading && !!legalEntityId}
        error={list.error}
        columns={[
          { title: t('bonus.field.code'), dataIndex: 'employeeNo' },
          { title: t('bonus.eligibleCol'), dataIndex: 'eligible', render: (e: boolean) => (e ? <Tag color="green">✓</Tag> : <Tag>–</Tag>) },
          { title: t('bonus.reasonCol'), dataIndex: 'reasonCode', render: (r: string) => t(`bonus.reason.${r}`, { defaultValue: r }) },
          { title: t('bonus.worked'), dataIndex: 'workedUnits' },
          { title: t('bonus.factor'), dataIndex: 'prorationFactor' },
          { title: t('bonus.amount'), dataIndex: 'amount', align: 'right', render: (a: number) => formatMoney(a) },
          { title: t('bonus.statusCol'), dataIndex: 'status', render: (s: string) => t(`bonus.rowStatus.${s}`) },
        ]}
      />
      <PermissionGate anyOf={P.BONUS_RULE_UPDATE}>
        <Space wrap style={{ marginTop: 12 }}>
          <PayGroupPicker aria-label={t('bonus.field.payGroup')} style={{ width: 240 }} value={payGroupId} onChange={(g?: UUID) => { setPayGroupId(g); setPayPeriodId(undefined); }} />
          <PayPeriodSelect aria-label={t('bonus.field.period')} payGroupId={payGroupId} style={{ width: 200 }} value={payPeriodId} onChange={setPayPeriodId} />
          <Button
            disabled={!payPeriodId || !legalEntityId}
            loading={apply.isPending}
            onClick={() =>
              void apply
                .mutateAsync({ year, legalEntityId: legalEntityId ?? null, payPeriodId: payPeriodId as UUID })
                .then((r) => fb.done(t('bonus.applied', { count: r.applied })), fb.failed)
            }
          >
            {t('bonus.apply')}
          </Button>
        </Space>
      </PermissionGate>
    </Card>
  );
}
