import { useState } from 'react';
import { Button, Checkbox, DatePicker, Form, Input, Select, Space, Tabs, Tag } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, MoneyInput, PageHeader, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate, formatMoney } from '@/shared/format';
import { fromIsoDate, GradeName, GradeSelect, LegalEntityName, LegalEntitySelect, toIsoDate } from '../../common';
import { PeoplePermissions as P } from '../../permissions';
import {
  ENFORCEMENTS,
  EXPENSE_CATEGORIES,
  LIMIT_BASES,
  REIMBURSEMENT_ROUTES,
  TRIP_SCOPES,
  type ExpenseLimitView,
  type ExpenseTypeConfig,
} from './api';
import { EXPENSE_NS } from './i18n';
import { useExpenseConfigActions, useExpenseLimits, useExpenseTypeConfigs } from './queries';

type TypeForm = Omit<ExpenseTypeConfig, 'id' | 'version'>;

interface LimitForm {
  expenseTypeId: UUID;
  legalEntityId?: UUID | null;
  gradeId?: UUID | null;
  tripScope: string;
  basis: string;
  limitAmount: number;
  currencyCode: string;
  enforcement: string;
  validFrom: Dayjs;
  validTo?: Dayjs | null;
}

const TYPE_DEFAULTS: Partial<TypeForm> = {
  category: 'OTHER',
  reimbursementRoute: 'FINANCE_EXPORT',
  receiptRequired: true,
  vatInvoiceRequired: false,
  taxable: false,
  businessTripRequired: false,
  active: true,
};

/** Expense types with their reimbursement route and PIT flag (BR-PPL-110/112). */
function ExpenseTypesTab() {
  const { t } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const q = useExpenseTypeConfigs();
  const { saveType } = useExpenseConfigActions();
  const [editing, setEditing] = useState<ExpenseTypeConfig | 'new' | null>(null);
  const [form] = Form.useForm<TypeForm>();
  const route = Form.useWatch('reimbursementRoute', form);
  const current = editing && editing !== 'new' ? editing : null;

  const submit = async () => {
    const v = await form.validateFields();
    try {
      await saveType.mutateAsync({
        id: current?.id,
        body: {
          ...v,
          code: current ? current.code : v.code.trim().toUpperCase(),
          name: v.name.trim(),
          payComponentCode: v.reimbursementRoute === 'PAYROLL' ? v.payComponentCode?.trim() || null : null,
          glAccountCode: v.glAccountCode?.trim() || null,
          version: current?.version,
        },
      });
      if (current) fb.saved();
      else fb.created();
      setEditing(null);
    } catch {
      /* shown in the drawer */
    }
  };

  const yes = (v: boolean) => (v ? t('config.yes') : '');
  return (
    <>
      <Space style={{ marginBottom: 12 }}>
        <PermissionGate anyOf={P.EXPENSE_CONFIG}>
          <Button type="primary" onClick={() => setEditing('new')}>
            {t('config.newType')}
          </Button>
        </PermissionGate>
      </Space>
      <DataTable<ExpenseTypeConfig>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('config.typesEmpty') }}
        columns={[
          { title: t('config.code'), dataIndex: 'code' },
          { title: t('config.name'), dataIndex: 'name' },
          { title: t('config.category'), dataIndex: 'category', render: (v: string) => t(`config.categories.${v}`, { defaultValue: v }) },
          {
            title: t('config.route'),
            key: 'route',
            render: (_, r) => (
              <span>
                {t(`config.routes.${r.reimbursementRoute}`, { defaultValue: r.reimbursementRoute })}
                {r.payComponentCode ? ` · ${r.payComponentCode}` : ''}
              </span>
            ),
          },
          { title: t('config.taxable'), dataIndex: 'taxable', render: yes },
          { title: t('config.receiptRequired'), dataIndex: 'receiptRequired', render: yes },
          { title: t('config.vatInvoiceRequired'), dataIndex: 'vatInvoiceRequired', render: yes },
          { title: t('config.businessTripRequired'), dataIndex: 'businessTripRequired', render: yes },
          { title: t('config.gl'), dataIndex: 'glAccountCode' },
          {
            title: t('common.status'),
            dataIndex: 'active',
            render: (v: boolean) => <Tag color={v ? 'green' : 'default'}>{v ? t('config.active') : t('config.inactive')}</Tag>,
          },
          {
            key: 'actions',
            render: (_, r) => (
              <PermissionGate anyOf={P.EXPENSE_CONFIG}>
                <Button size="small" aria-label={t('config.editType', { code: r.code })} onClick={() => setEditing(r)}>
                  {t('config.edit')}
                </Button>
              </PermissionGate>
            ),
          },
        ]}
      />
      <FormDrawer
        open={!!editing}
        onClose={() => setEditing(null)}
        title={current ? t('config.editType', { code: current.code }) : t('config.newType')}
        onSubmit={() => void submit()}
        submitting={saveType.isPending}
        error={saveType.error}
      >
        <Form form={form} layout="vertical" initialValues={current ?? TYPE_DEFAULTS}>
          <Form.Item name="code" label={t('config.code')} rules={[{ required: true, whitespace: true }]} extra={current ? t('config.codeFixed') : undefined}>
            <Input disabled={!!current} />
          </Form.Item>
          <Form.Item name="name" label={t('config.name')} rules={[{ required: true, whitespace: true }]}>
            <Input />
          </Form.Item>
          <Form.Item name="category" label={t('config.category')} rules={[{ required: true }]}>
            <Select aria-label={t('config.category')} options={EXPENSE_CATEGORIES.map((c) => ({ value: c, label: t(`config.categories.${c}`) }))} />
          </Form.Item>
          <Form.Item name="reimbursementRoute" label={t('config.route')} rules={[{ required: true }]} extra={t('config.routeHint')}>
            <Select aria-label={t('config.route')} options={REIMBURSEMENT_ROUTES.map((r) => ({ value: r, label: t(`config.routes.${r}`) }))} />
          </Form.Item>
          {route === 'PAYROLL' ? (
            <Form.Item name="payComponentCode" label={t('config.payComponent')} rules={[{ required: true, whitespace: true, message: t('errors.pay-component-required') }]}>
              <Input />
            </Form.Item>
          ) : null}
          <Form.Item name="glAccountCode" label={t('config.gl')}>
            <Input />
          </Form.Item>
          <Form.Item name="taxable" valuePropName="checked">
            <Checkbox>{t('config.taxable')}</Checkbox>
          </Form.Item>
          <Form.Item name="receiptRequired" valuePropName="checked">
            <Checkbox>{t('config.receiptRequired')}</Checkbox>
          </Form.Item>
          <Form.Item name="vatInvoiceRequired" valuePropName="checked">
            <Checkbox>{t('config.vatInvoiceRequired')}</Checkbox>
          </Form.Item>
          <Form.Item name="businessTripRequired" valuePropName="checked">
            <Checkbox>{t('config.businessTripRequired')}</Checkbox>
          </Form.Item>
          <Form.Item name="active" valuePropName="checked">
            <Checkbox>{t('config.active')}</Checkbox>
          </Form.Item>
        </Form>
      </FormDrawer>
    </>
  );
}

/** Policy limits per type, legal entity, grade and trip scope, with WARN / BLOCK enforcement (BR-PPL-110). */
function ExpenseLimitsTab() {
  const { t } = useTranslation(EXPENSE_NS);
  const fb = useFeedback();
  const [typeId, setTypeId] = useState<UUID | undefined>();
  const types = useExpenseTypeConfigs();
  const q = useExpenseLimits(typeId);
  const { saveLimit, deleteLimit } = useExpenseConfigActions();
  const [editing, setEditing] = useState<ExpenseLimitView | 'new' | null>(null);
  const [form] = Form.useForm<LimitForm>();
  const currency = Form.useWatch('currencyCode', form);
  const current = editing && editing !== 'new' ? editing : null;
  const typeOptions = (types.data ?? []).map((ty) => ({ value: ty.id, label: `${ty.code} – ${ty.name}` }));

  const submit = async () => {
    const v = await form.validateFields();
    try {
      await saveLimit.mutateAsync({
        id: current?.id,
        body: {
          expenseTypeId: current ? current.expenseTypeId : v.expenseTypeId,
          legalEntityId: v.legalEntityId ?? null,
          gradeId: v.gradeId ?? null,
          tripScope: v.tripScope,
          basis: v.basis,
          limitAmount: v.limitAmount,
          currencyCode: v.currencyCode?.trim().toUpperCase() || 'VND',
          enforcement: v.enforcement,
          validFrom: toIsoDate(v.validFrom)!,
          validTo: toIsoDate(v.validTo),
          version: current?.version,
        },
      });
      if (current) fb.saved();
      else fb.created();
      setEditing(null);
    } catch {
      /* shown in the drawer */
    }
  };
  const remove = async (l: ExpenseLimitView) => {
    try {
      await deleteLimit.mutateAsync(l.id);
      fb.deleted();
    } catch (e) {
      fb.failed(e);
    }
  };

  const initial: Partial<LimitForm> = current
    ? {
        ...current,
        validFrom: fromIsoDate(current.validFrom) ?? undefined,
        validTo: fromIsoDate(current.validTo),
      }
    : { expenseTypeId: typeId, tripScope: 'ANY', basis: 'PER_ITEM', enforcement: 'WARN', currencyCode: 'VND', validFrom: dayjs().startOf('month') };

  return (
    <>
      <Space style={{ marginBottom: 12 }} wrap>
        <Select<UUID>
          allowClear
          showSearch
          optionFilterProp="label"
          aria-label={t('config.filterType')}
          placeholder={t('config.allTypes')}
          style={{ width: 280 }}
          value={typeId}
          onChange={setTypeId}
          options={typeOptions}
        />
        <PermissionGate anyOf={P.EXPENSE_CONFIG}>
          <Button type="primary" onClick={() => setEditing('new')}>
            {t('config.newLimit')}
          </Button>
        </PermissionGate>
      </Space>
      <DataTable<ExpenseLimitView>
        data={q.data}
        isLoading={q.isLoading}
        error={q.error}
        locale={{ emptyText: t('config.limitsEmpty') }}
        columns={[
          { title: t('config.type'), dataIndex: 'expenseTypeCode' },
          { title: t('config.legalEntity'), dataIndex: 'legalEntityId', render: (v?: UUID | null) => (v ? <LegalEntityName id={v} /> : t('config.allEntities')) },
          { title: t('config.grade'), dataIndex: 'gradeId', render: (v?: UUID | null) => (v ? <GradeName id={v} /> : t('config.allGrades')) },
          { title: t('config.tripScope'), dataIndex: 'tripScope', render: (v: string) => t(`config.scopes.${v}`, { defaultValue: v }) },
          { title: t('config.basis'), dataIndex: 'basis', render: (v: string) => t(`config.bases.${v}`, { defaultValue: v }) },
          { title: t('config.limit'), key: 'amount', align: 'right', render: (_, l) => formatMoney(l.limitAmount, l.currencyCode) },
          {
            title: t('config.enforcement'),
            dataIndex: 'enforcement',
            render: (v: string) => <Tag color={v === 'BLOCK' ? 'red' : 'gold'}>{t(`config.enforcements.${v}`, { defaultValue: v })}</Tag>,
          },
          { title: t('config.validFrom'), dataIndex: 'validFrom', render: (v: string) => formatDate(v) },
          { title: t('config.validTo'), dataIndex: 'validTo', render: (v?: string | null) => formatDate(v) },
          {
            key: 'actions',
            render: (_, l) => (
              <PermissionGate anyOf={P.EXPENSE_CONFIG}>
                <Space size="small">
                  <Button size="small" onClick={() => setEditing(l)}>
                    {t('config.edit')}
                  </Button>
                  <ConfirmButton size="small" danger title={t('config.confirmDelete')} onConfirm={() => remove(l)}>
                    {t('config.delete')}
                  </ConfirmButton>
                </Space>
              </PermissionGate>
            ),
          },
        ]}
      />
      <FormDrawer
        open={!!editing}
        onClose={() => setEditing(null)}
        title={current ? t('config.editLimit') : t('config.newLimit')}
        onSubmit={() => void submit()}
        submitting={saveLimit.isPending}
        error={saveLimit.error}
      >
        <Form form={form} layout="vertical" initialValues={initial}>
          <Form.Item name="expenseTypeId" label={t('config.type')} rules={[{ required: true }]}>
            <Select<UUID> aria-label={t('config.type')} showSearch optionFilterProp="label" disabled={!!current} options={typeOptions} />
          </Form.Item>
          <Form.Item name="legalEntityId" label={t('config.legalEntity')} extra={t('config.blankAll')}>
            <LegalEntitySelect />
          </Form.Item>
          <Form.Item name="gradeId" label={t('config.grade')} extra={t('config.blankAll')}>
            <GradeSelect />
          </Form.Item>
          <Space size="middle" wrap>
            <Form.Item name="tripScope" label={t('config.tripScope')} rules={[{ required: true }]}>
              <Select aria-label={t('config.tripScope')} style={{ width: 180 }} options={TRIP_SCOPES.map((s) => ({ value: s, label: t(`config.scopes.${s}`) }))} />
            </Form.Item>
            <Form.Item name="basis" label={t('config.basis')} rules={[{ required: true }]}>
              <Select aria-label={t('config.basis')} style={{ width: 180 }} options={LIMIT_BASES.map((b) => ({ value: b, label: t(`config.bases.${b}`) }))} />
            </Form.Item>
          </Space>
          <Space size="middle" wrap align="start">
            <Form.Item name="limitAmount" label={t('config.limit')} rules={[{ required: true }]}>
              <MoneyInput min={1} currency={currency || 'VND'} style={{ width: 240 }} />
            </Form.Item>
            <Form.Item name="currencyCode" label={t('config.currency')} rules={[{ required: true, len: 3 }]}>
              <Input style={{ width: 90 }} maxLength={3} />
            </Form.Item>
          </Space>
          <Form.Item name="enforcement" label={t('config.enforcement')} rules={[{ required: true }]} extra={t('config.enforcementHint')}>
            <Select aria-label={t('config.enforcement')} options={ENFORCEMENTS.map((e) => ({ value: e, label: t(`config.enforcements.${e}`) }))} />
          </Form.Item>
          <Space size="middle" wrap>
            <Form.Item name="validFrom" label={t('config.validFrom')} rules={[{ required: true }]}>
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
            <Form.Item
              name="validTo"
              label={t('config.validTo')}
              dependencies={['validFrom']}
              rules={[
                ({ getFieldValue }) => ({
                  validator: (_, v?: Dayjs | null) =>
                    !v || !getFieldValue('validFrom') || v.isAfter(getFieldValue('validFrom'), 'day')
                      ? Promise.resolve()
                      : Promise.reject(new Error(t('errors.invalid-limit-period'))),
                }),
              ]}
            >
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
          </Space>
        </Form>
      </FormDrawer>
    </>
  );
}

/** Expense configuration (BR-PPL-110/112): types, reimbursement routes and policy limits; `hr.expense.config`. */
export function ExpenseConfigPage() {
  const { t } = useTranslation(EXPENSE_NS);
  return (
    <div>
      <PageHeader title={t('config.title')} />
      <Tabs
        items={[
          { key: 'types', label: t('config.typesTab'), children: <ExpenseTypesTab /> },
          { key: 'limits', label: t('config.limitsTab'), children: <ExpenseLimitsTab /> },
        ]}
      />
    </div>
  );
}
