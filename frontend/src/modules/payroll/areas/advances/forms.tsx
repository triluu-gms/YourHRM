import { Alert, DatePicker, Form, Input, Radio } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, MoneyInput, StatusTag, useFeedback } from '@/shared/components';
import { formatMoney, ISO_DATE } from '@/shared/format';
import { clean, EmployeeSelect } from '../../common';
import { PAY_CHANNELS } from './api';
import { useAdvanceCap, useRequestAdvance } from './queries';
import { ADVANCES_NS } from './i18n';

const MONTH_FORMAT = 'MM/YYYY';
const monthIso = (d: Dayjs | null | undefined) => (d ? d.startOf('month').format(ISO_DATE) : null);

interface Values {
  employmentId?: UUID;
  deductionMonth: Dayjs;
  amount: number;
  payChannel: string;
  reason?: string;
}

/** Colours of the advance statuses. */
export function AdvanceStatusTag({ status }: { status: string }) {
  const { t } = useTranslation(ADVANCES_NS);
  return <StatusTag status={status} labels={{ [status]: t(`status.${status}`, { defaultValue: status }) }} />;
}

/**
 * A salary advance request (BR-PAY-090): C&amp;B picks the employee and the pay channel; in ESS the employee is the
 * caller and finance pays it. The cap of the deduction month is shown while typing.
 */
export function RequestAdvanceDrawer({
  self,
  employmentId,
  legalEntityId,
  onClose,
}: {
  self: boolean;
  employmentId?: UUID;
  legalEntityId?: UUID;
  onClose: () => void;
}) {
  const { t } = useTranslation(ADVANCES_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const request = useRequestAdvance(self);
  const picked = Form.useWatch('employmentId', form) as UUID | undefined;
  const month = Form.useWatch('deductionMonth', form) as Dayjs | undefined;
  const emp = self ? employmentId : picked;
  const cap = useAdvanceCap(self, emp, monthIso(month));

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      await request.mutateAsync({
        employmentId: (self ? employmentId : v.employmentId) as UUID,
        deductionMonth: monthIso(v.deductionMonth) as string,
        amount: v.amount,
        payChannel: self ? null : v.payChannel,
        reason: clean(v.reason),
      });
      fb.done(t('request.done'));
      onClose();
    } catch {
      // shown in the drawer
    }
  };

  return (
    <FormDrawer open onClose={onClose} title={t('request.title')} submitLabel={t('request.submit')} onSubmit={() => void submit()} submitting={request.isPending} error={request.error}>
      <Alert type="info" showIcon style={{ marginBottom: 16 }} message={t('request.hint')} />
      <Form<Values> form={form} layout="vertical" initialValues={{ deductionMonth: dayjs().startOf('month'), payChannel: 'OUTSIDE_PAYROLL' }}>
        {self ? null : (
          <Form.Item name="employmentId" label={t('field.employee')} rules={[{ required: true, message: t('request.employeeRequired') }]}>
            <EmployeeSelect legalEntityId={legalEntityId} />
          </Form.Item>
        )}
        <Form.Item name="deductionMonth" label={t('field.deductionMonth')} extra={t('request.monthHint')} rules={[{ required: true }]}>
          <DatePicker picker="month" format={MONTH_FORMAT} style={{ width: '100%' }} disabledDate={(d) => d.isBefore(dayjs().startOf('month'))} />
        </Form.Item>
        {cap.data ? (
          <Alert
            type={cap.data.salary == null ? 'warning' : 'success'}
            showIcon
            style={{ marginBottom: 16 }}
            message={
              cap.data.salary == null
                ? t('cap.noSalary')
                : t('cap.available', { available: formatMoney(cap.data.available), cap: formatMoney(cap.data.cap), pct: cap.data.maxPercent })
            }
          />
        ) : null}
        <Form.Item
          name="amount"
          label={t('field.amount')}
          rules={[
            { required: true, message: t('request.amountRequired') },
            {
              validator: (_, v: number | undefined) =>
                cap.data && v != null && v > cap.data.available ? Promise.reject(new Error(t('request.overCap'))) : Promise.resolve(),
            },
          ]}
        >
          <MoneyInput min={1} style={{ width: '100%' }} />
        </Form.Item>
        {self ? null : (
          <Form.Item name="payChannel" label={t('field.payChannel')}>
            <Radio.Group options={PAY_CHANNELS.map((c) => ({ value: c, label: t(`channel.${c}`) }))} />
          </Form.Item>
        )}
        <Form.Item name="reason" label={t('field.reason')}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
