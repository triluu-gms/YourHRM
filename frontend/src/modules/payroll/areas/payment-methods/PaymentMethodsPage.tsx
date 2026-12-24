import { useState } from 'react';
import { Alert, Button, DatePicker, Form, Input, InputNumber, Radio, Space } from 'antd';
import { PlusOutlined } from '@ant-design/icons';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { PermissionGate, usePermission } from '@/shared/auth';
import { ConfirmButton, DataTable, FormDrawer, MoneyInput, PageHeader, StatusTag, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatMoney } from '@/shared/format';
import { clean, EmployeeSelect, iso, LegalEntitySelect, useLegalEntities, Validity } from '../../common';
import { PayrollPermissions as P } from '../../permissions';
import { CASH_TYPES, PAYMENT_METHODS, type PaymentMethod } from './api';
import { useCreatePaymentMethod, useEndPaymentMethod, usePaymentMethods } from './queries';
import { METHODS_NS } from './i18n';

/** Payment methods of employees (BR-PAY-111): cash or part cash; the bank account split itself is People's. */
export function PaymentMethodsPage() {
  const { t } = useTranslation(METHODS_NS);
  const fb = useFeedback();
  const les = useLegalEntities();
  const [picked, setPicked] = useState<UUID | null | undefined>();
  const [employmentId, setEmploymentId] = useState<UUID | undefined>();
  const [creating, setCreating] = useState(false);
  const canUpdate = usePermission(P.PAYMENT_METHOD_UPDATE);
  const legalEntityId = picked === undefined ? les.data?.[0]?.id : (picked ?? undefined);
  const list = usePaymentMethods({ legalEntityId, employmentId });
  const end = useEndPaymentMethod();

  const act = (fn: () => Promise<unknown>) => async () => {
    try {
      await fn();
      fb.done(t('action.done'));
    } catch (e) {
      fb.failed(e);
    }
  };

  return (
    <div>
      <PageHeader
        title={t('title')}
        subTitle={t('subTitle')}
        extra={
          <PermissionGate anyOf={P.PAYMENT_METHOD_UPDATE}>
            <Button type="primary" icon={<PlusOutlined />} onClick={() => setCreating(true)}>
              {t('create.button')}
            </Button>
          </PermissionGate>
        }
      >
        <Space wrap>
          <LegalEntitySelect aria-label={t('field.legalEntity')} placeholder={t('field.legalEntity')} style={{ width: 260 }} value={legalEntityId} onChange={(v) => setPicked(v ?? null)} />
          <EmployeeSelect aria-label={t('field.employee')} legalEntityId={legalEntityId} style={{ width: 280 }} value={employmentId} onChange={setEmploymentId} />
        </Space>
      </PageHeader>
      {!legalEntityId && !employmentId ? <Alert type="info" showIcon message={t('pickFilter')} /> : null}
      {legalEntityId || employmentId ? (
        <DataTable<PaymentMethod>
          data={list.data ?? []}
          isLoading={list.isLoading}
          error={list.error}
          locale={{ emptyText: t('empty') }}
          columns={[
            { title: t('field.employee'), key: 'emp', render: (_, m) => `${m.employeeNo ?? ''} – ${m.fullName ?? ''}` },
            { title: t('field.method'), dataIndex: 'method', render: (x: string) => t(`method.${x}`, { defaultValue: x }) },
            {
              title: t('field.cashPart'),
              key: 'cash',
              align: 'right',
              render: (_, m) => (m.method !== 'MIXED' || m.cashValue == null ? '' : m.cashType === 'PERCENT' ? `${m.cashValue} %` : formatMoney(m.cashValue)),
            },
            { title: t('field.validity'), key: 'valid', render: (_, m) => <Validity from={m.validFrom} to={m.validTo} /> },
            { title: t('field.reason'), dataIndex: 'reason' },
            { title: t('field.status'), dataIndex: 'status', render: (s: string) => <StatusTag status={s} labels={{ [s]: t(`status.${s}`, { defaultValue: s }) }} /> },
            {
              title: '',
              key: 'actions',
              align: 'right',
              render: (_, m) =>
                canUpdate && m.status === 'ACTIVE' && !m.validTo ? (
                  <Space>
                    {dayjs().isAfter(dayjs(m.validFrom)) ? (
                      <ConfirmButton size="small" title={t('action.endConfirm')} onConfirm={act(() => end.mutateAsync({ id: m.id, validTo: dayjs().format('YYYY-MM-DD'), version: m.version }))}>
                        {t('action.end')}
                      </ConfirmButton>
                    ) : null}
                    <ConfirmButton size="small" danger title={t('action.cancelConfirm')} onConfirm={act(() => end.mutateAsync({ id: m.id, validTo: null, version: m.version }))}>
                      {t('action.cancel')}
                    </ConfirmButton>
                  </Space>
                ) : null,
            },
          ]}
        />
      ) : null}
      {creating ? <CreateMethodDrawer legalEntityId={legalEntityId} onClose={() => setCreating(false)} /> : null}
    </div>
  );
}

interface Values {
  employmentId: UUID;
  method: string;
  cashType?: string;
  cashValue?: number;
  validFrom: Dayjs;
  validTo?: Dayjs;
  reason?: string;
}

function CreateMethodDrawer({ legalEntityId, onClose }: { legalEntityId?: UUID; onClose: () => void }) {
  const { t } = useTranslation(METHODS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const create = useCreatePaymentMethod();
  const method = Form.useWatch('method', form) ?? 'CASH';
  const cashType = Form.useWatch('cashType', form) ?? 'PERCENT';

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await create.mutateAsync({
        employmentId: v.employmentId,
        method: v.method,
        cashType: v.method === 'MIXED' ? v.cashType : null,
        cashValue: v.method === 'MIXED' ? v.cashValue : null,
        validFrom: iso(v.validFrom) as string,
        validTo: iso(v.validTo),
        reason: clean(v.reason),
      });
      fb.done(t('create.done'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} title={t('create.title')} onSubmit={() => void submit()} submitting={create.isPending} error={create.error}>
      <Form<Values> form={form} layout="vertical" initialValues={{ method: 'CASH', cashType: 'PERCENT', validFrom: dayjs().startOf('month') }}>
        <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true, message: t('create.employeeRequired') }]}>
          <EmployeeSelect legalEntityId={legalEntityId} />
        </Form.Item>
        <Form.Item name="method" label={t('field.method')}>
          <Radio.Group options={PAYMENT_METHODS.filter((m) => m !== 'TRANSFER').map((m) => ({ value: m, label: t(`method.${m}`) }))} />
        </Form.Item>
        {method === 'MIXED' ? (
          <>
            <Form.Item name="cashType" label={t('field.cashType')}>
              <Radio.Group options={CASH_TYPES.map((c) => ({ value: c, label: t(`cashType.${c}`) }))} />
            </Form.Item>
            <Form.Item
              name="cashValue"
              label={t('field.cashValue')}
              rules={[
                { required: true, message: t('create.cashValueRequired') },
                {
                  validator: (_, v: number | undefined) =>
                    cashType === 'PERCENT' && v != null && (v <= 0 || v >= 100) ? Promise.reject(new Error(t('create.percentRange'))) : Promise.resolve(),
                },
              ]}
            >
              {cashType === 'PERCENT' ? <InputNumber<number> min={0.01} max={99.99} addonAfter="%" style={{ width: '100%' }} /> : <MoneyInput min={1} style={{ width: '100%' }} />}
            </Form.Item>
          </>
        ) : null}
        <Space style={{ width: '100%' }} size="middle">
          <Form.Item name="validFrom" label={t('field.validFrom')} rules={[{ required: true, message: t('create.validFromRequired') }]}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          <Form.Item name="validTo" label={t('field.validTo')}>
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
        </Space>
        <Form.Item name="reason" label={t('field.reason')}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
