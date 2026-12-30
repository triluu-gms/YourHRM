import { useState } from 'react';
import { App, DatePicker, Form, Input, Select, Space, TimePicker, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { ISODate, UUID } from '@/shared/api';
import { FormDrawer, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatDate } from '@/shared/format';
import { applyFieldErrors, timesToInstants } from '../timesheets/components';
import { RequestFilesInput, attachToRequest, uploadCorrectionEvidence } from '../timesheets/attachments';
import '../timesheets/i18n';
import { CORRECTION_TYPES, type CorrectionType } from './requestsApi';
import { useEmploymentChoice } from './queries';
import { useRequestableCodes, useRequestMyCorrection } from './requestsQueries';
import { iso, useLang } from './shared';
import { ESS_REQUESTS_NS } from './requestsI18n';

interface Values {
  workDate?: Dayjs;
  correctionType: CorrectionType;
  inTime?: Dayjs | null;
  outTime?: Dayjs | null;
  requestedCode?: string;
  reasonText: string;
  files?: File[];
}

/**
 * The employee asks to correct one of their days (BR-ATT-036; BRD review Q5: required in ESS, R2-06): missing or
 * wrong punch, client site, business trip / WFH, with a reason and supporting files. It goes through Core's workflow
 * `att.ATT_CORRECTION`. The files are kept on the correction as evidence of the employment (HR / payroll see them) and
 * attached to the workflow request (Core's workflow attachments, as in the approver's task drawer). Needs
 * `att.timesheet_correction.request` (SELF scope through the ESS role).
 */
export function RequestCorrectionDrawer({
  open,
  onClose,
  employmentId,
  workDate,
}: {
  open: boolean;
  onClose: () => void;
  employmentId: UUID | undefined;
  /** The day to correct; when omitted the employee picks it. */
  workDate?: ISODate | null;
}) {
  const { t } = useTranslation(ESS_REQUESTS_NS);
  const { t: tt } = useTranslation('att-timesheets');
  const lang = useLang();
  const fb = useFeedback();
  const { message } = App.useApp();
  const [form] = Form.useForm<Values>();
  const request = useRequestMyCorrection();
  const [attaching, setAttaching] = useState(false);
  const type = Form.useWatch('correctionType', form);
  const isCode = type === 'CODE_CHANGE';
  const codes = useRequestableCodes(lang, open && isCode);
  const choice = useEmploymentChoice();
  // the files belong to the employment: the chosen one, else my only one
  const owner = employmentId ?? choice.employments[0]?.employmentId;

  const submit = async () => {
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return;
    }
    const day = workDate ?? (v.workDate ? iso(v.workDate) : undefined);
    if (!day) return;
    const times = isCode ? { inAt: null, outAt: null } : timesToInstants(day, v.inTime, v.outTime);
    try {
      const files = v.files ?? [];
      if (files.length > 0) setAttaching(true);
      const evidence = files.length > 0 ? await uploadCorrectionEvidence(owner, files) : null;
      const row = await request.mutateAsync({
        employmentId,
        workDate: day,
        correctionType: v.correctionType,
        requestedIn: times.inAt,
        requestedOut: times.outAt,
        requestedCode: isCode ? (v.requestedCode ?? null) : null,
        reasonText: v.reasonText.trim(),
        attachmentDocumentIds: evidence?.ids.length ? evidence.ids : null,
      });
      const failed = [...(evidence?.failed ?? [])];
      if (evidence && evidence.accepted.length > 0 && row.workflowInstanceId) {
        const r = await attachToRequest(row.workflowInstanceId, evidence.accepted, v.reasonText.trim());
        failed.push(...r.failed.filter((n) => !failed.includes(n)));
      }
      setAttaching(false);
      if (failed.length > 0) message.warning(tt('attachments.failed', { names: failed.join(', ') }));
      fb.done(t('correction.done'));
      form.resetFields();
      onClose();
    } catch (e) {
      setAttaching(false);
      applyFieldErrors(form, e);
    }
  };

  const timeRule = (which: 'in' | 'out') => ({
    validator: (_: unknown, value: Dayjs | null | undefined) => {
      const other = form.getFieldValue(which === 'in' ? 'outTime' : 'inTime') as Dayjs | null | undefined;
      if (type === 'WRONG_TIME' && !value) return Promise.reject(new Error(t('correction.bothTimes')));
      if ((type === 'MISSING_PUNCH' || type === 'FORGOT_CHECKIN') && !value && !other) {
        return Promise.reject(new Error(t('correction.oneTime')));
      }
      return Promise.resolve();
    },
  });

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={workDate ? t('correction.titleFor', { date: formatDate(workDate) }) : t('correction.title')}
      onSubmit={() => void submit()}
      submitting={request.isPending || attaching}
      error={request.error}
      submitLabel={t('correction.submit')}
    >
      <Typography.Paragraph type="secondary">{t('correction.help')}</Typography.Paragraph>
      <Form<Values> form={form} layout="vertical" initialValues={{ correctionType: 'MISSING_PUNCH' }}>
        {workDate ? null : (
          <Form.Item name="workDate" label={t('correction.workDate')} rules={[{ required: true, message: t('correction.workDateRequired') }]}>
            <DatePicker format={DATE_FORMAT} disabledDate={(d) => d.isAfter(dayjs(), 'day')} />
          </Form.Item>
        )}
        <Form.Item name="correctionType" label={t('correction.type')} rules={[{ required: true }]}>
          <Select<CorrectionType> options={CORRECTION_TYPES.map((c) => ({ value: c, label: t(`correction.types.${c}`) }))} />
        </Form.Item>
        {isCode ? (
          <Form.Item name="requestedCode" label={t('correction.code')} rules={[{ required: true, message: t('correction.codeRequired') }]}>
            <Select<string>
              loading={codes.isLoading}
              options={(codes.data ?? []).map((c) => ({ value: c.code, label: `${c.code} – ${c.label}` }))}
            />
          </Form.Item>
        ) : (
          <Space wrap>
            <Form.Item name="inTime" label={t('correction.inTime')} dependencies={['outTime', 'correctionType']} rules={[timeRule('in')]}>
              <TimePicker format="HH:mm" />
            </Form.Item>
            <Form.Item
              name="outTime"
              label={t('correction.outTime')}
              extra={t('correction.nextDay')}
              dependencies={['inTime', 'correctionType']}
              rules={[timeRule('out')]}
            >
              <TimePicker format="HH:mm" />
            </Form.Item>
          </Space>
        )}
        <Form.Item name="reasonText" label={t('correction.reason')} rules={[{ required: true, whitespace: true, message: t('correction.reasonRequired') }]}>
          <Input.TextArea rows={3} maxLength={1000} />
        </Form.Item>
        <Form.Item name="files" label={tt('attachments.label')}>
          <RequestFilesInput disabled={request.isPending || attaching} />
        </Form.Item>
      </Form>
    </FormDrawer>
  );
}
