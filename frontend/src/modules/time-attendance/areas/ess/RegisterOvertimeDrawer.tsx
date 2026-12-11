import { DatePicker, Form, Input, Space, TimePicker, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { FindingsList, NS as OVERTIME_NS, findingsOf } from '../overtime/components';
import { useRegisterOvertime } from './requestsQueries';
import { iso } from './shared';
import { ESS_REQUESTS_NS } from './requestsI18n';

interface Values {
  workDate: Dayjs;
  startTime: Dayjs;
  endTime: Dayjs;
  reason?: string;
}

/**
 * The employee registers their own overtime (BR-ATT-040; BRD review Q5): the request carries their consent (method
 * ESS) and is submitted at once through the same checks as the HR path (daily limit, monthly / yearly caps per legal
 * entity, protected worker, overlap with the shift). A blocking check refuses it (422, shown in the drawer) and
 * nothing is kept. Needs `att.overtime.request` (SELF scope through the ESS role).
 */
export function RegisterOvertimeDrawer({
  open,
  onClose,
  employmentId,
}: {
  open: boolean;
  onClose: () => void;
  employmentId: UUID | undefined;
}) {
  const { t } = useTranslation(ESS_REQUESTS_NS);
  const { t: to } = useTranslation(OVERTIME_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const register = useRegisterOvertime();

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    try {
      const o = await register.mutateAsync({
        employmentId,
        workDate: iso(v.workDate),
        startTime: v.startTime.format('HH:mm'),
        endTime: v.endTime.format('HH:mm'),
        reason: v.reason?.trim() || undefined,
      });
      const warnings = o.findings.filter((f) => f.severity === 'WARN');
      const notes = warnings.map((w) => to(`finding.${w.code}`, { defaultValue: w.message }));
      fb.done(notes.length > 0 ? `${t('overtime.submitted')} ${t('overtime.warnings')}: ${notes.join(' ')}` : t('overtime.submitted'));
      form.resetFields();
      onClose();
    } catch {
      // shown by the drawer (ProblemAlert with the blocking finding)
    }
  };

  return (
    <FormDrawer
      open={open}
      onClose={() => {
        register.reset();
        onClose();
      }}
      title={t('overtime.registerTitle')}
      onSubmit={() => void submit()}
      submitting={register.isPending}
      error={register.error}
      submitLabel={t('overtime.submit')}
    >
      <Typography.Paragraph type="secondary">{t('overtime.registerHelp')}</Typography.Paragraph>
      <Form<Values> form={form} layout="vertical" onValuesChange={() => register.reset()}>
        <Form.Item name="workDate" label={t('overtime.workDate')} rules={[{ required: true, message: t('overtime.dateRequired') }]}>
          <DatePicker format={DATE_FORMAT} disabledDate={(d) => d.isBefore(dayjs().subtract(1, 'month'), 'day')} />
        </Form.Item>
        <Space wrap>
          <Form.Item name="startTime" label={t('overtime.startTime')} rules={[{ required: true, message: t('overtime.timeRequired') }]}>
            <TimePicker format="HH:mm" minuteStep={5} />
          </Form.Item>
          <Form.Item
            name="endTime"
            label={t('overtime.endTime')}
            extra={t('overtime.endNextDay')}
            rules={[{ required: true, message: t('overtime.timeRequired') }]}
          >
            <TimePicker format="HH:mm" minuteStep={5} />
          </Form.Item>
        </Space>
        <Form.Item name="reason" label={t('overtime.reason')}>
          <Input.TextArea rows={3} maxLength={1000} />
        </Form.Item>
      </Form>
      {findingsOf(register.error).length > 0 ? <FindingsList findings={findingsOf(register.error)} /> : null}
    </FormDrawer>
  );
}
