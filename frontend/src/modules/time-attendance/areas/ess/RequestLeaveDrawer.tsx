import { useEffect } from 'react';
import { Alert, Button, DatePicker, Form, Input, Radio, Select, Space, Tag, TimePicker, Typography } from 'antd';
import type { Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { DescriptionList, FormDrawer, ProblemAlert, useFeedback } from '@/shared/components';
import { DATE_FORMAT } from '@/shared/format';
import { LeaveAttachmentsField } from '../leave/LeaveAttachmentsField';
import { SiClaimFields, siFormToInput } from '../leave/NewLeaveRequestDrawer';
import type { DayPart, LeaveRequestBody, MyLeaveType } from './api';
import { usePreviewLeave, useRequestLeave } from './queries';
import { iso, qty } from './shared';
import { ESS_NS } from './i18n';
import './i18n';

type Unit = MyLeaveType['units'][number];

interface Values {
  leaveTypeId: UUID;
  unit?: Unit;
  startDate: Dayjs;
  endDate?: Dayjs | null;
  startPart: DayPart;
  endPart: DayPart;
  startTime?: Dayjs | null;
  endTime?: Dayjs | null;
  reason?: string;
  attachmentDocumentIds?: UUID[];
  si?: Parameters<typeof siFormToInput>[0];
}

const PARTS: DayPart[] = ['FULL', 'AM', 'PM'];

/**
 * Request leave from ESS (ATT-061, BR-ATT-061..063): every type offered on self-service (`/me/leave-types`), the ones
 * with a balance and the ones without (sick, maternity … which deduct nothing). The unit (day, half day, hour) follows
 * the type; hours are counted against the shift. Supporting documents are uploaded here and SI claim data is entered
 * when the type needs it. Preview the counted days / hours and the remaining balance, then submit (Core workflow
 * `att.LEAVE`). Needs `att.leave_request.create` (SELF scope).
 */
export function RequestLeaveDrawer({
  open,
  onClose,
  employmentId,
  leaveTypes,
}: {
  open: boolean;
  onClose: () => void;
  employmentId: UUID | undefined;
  leaveTypes: MyLeaveType[];
}) {
  const { t } = useTranslation(ESS_NS);
  const fb = useFeedback();
  const [form] = Form.useForm<Values>();
  const preview = usePreviewLeave();
  const submit = useRequestLeave();
  const typeId = Form.useWatch('leaveTypeId', form);
  const chosenUnit = Form.useWatch('unit', form);
  const type = leaveTypes.find((x) => x.id === typeId);
  const units: Unit[] = type?.units ?? ['DAY'];
  const unit: Unit = chosenUnit && units.includes(chosenUnit) ? chosenUnit : 'DAY';

  useEffect(() => {
    if (open) {
      preview.reset();
      submit.reset();
    }
    // eslint-disable-next-line react-hooks/exhaustive-deps
  }, [open]);

  const body = (v: Values): LeaveRequestBody => {
    const hourly = unit === 'HOUR';
    const half = unit === 'HALF_DAY';
    return {
      leaveTypeId: v.leaveTypeId,
      startDate: iso(v.startDate),
      endDate: hourly ? undefined : v.endDate ? iso(v.endDate) : undefined,
      startPart: hourly ? undefined : half ? v.startPart : 'FULL',
      endPart: hourly ? undefined : half ? v.endPart : 'FULL',
      startTime: hourly && v.startTime ? v.startTime.format('HH:mm') : undefined,
      endTime: hourly && v.endTime ? v.endTime.format('HH:mm') : undefined,
      reason: v.reason?.trim() || undefined,
      attachmentDocumentIds: v.attachmentDocumentIds?.length ? v.attachmentDocumentIds : undefined,
      siClaim: type?.requiresSiClaimData ? siFormToInput(v.si) : undefined,
    };
  };

  const runPreview = async () => {
    if (!employmentId) return;
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return; // the form shows the field errors
    }
    preview.mutate({ employmentId, body: body(v) });
  };

  const onSubmit = async () => {
    if (!employmentId) return;
    let v: Values;
    try {
      v = await form.validateFields();
    } catch {
      return; // the form shows the field errors
    }
    submit.mutate(
      { employmentId, body: body(v) },
      {
        onSuccess: () => {
          fb.done(t('request.submitted'));
          form.resetFields();
          onClose();
        },
      },
    );
  };

  const p = preview.data;
  /** Warnings are codes, some with an argument (`insufficient-balance 2026`). */
  const warningText = (w: string) => {
    const [code, arg] = w.split(' ');
    return t(`request.warningCodes.${code}`, { year: arg ?? '', defaultValue: w });
  };

  return (
    <FormDrawer
      open={open}
      onClose={onClose}
      title={t('request.title')}
      onSubmit={() => void onSubmit()}
      submitting={submit.isPending}
      submitLabel={t('request.submit')}
      error={submit.error}
      width={640}
      footerExtra={
        <Button onClick={() => void runPreview()} loading={preview.isPending}>
          {t('request.preview')}
        </Button>
      }
    >
      {!employmentId ? <Alert type="warning" showIcon message={t('request.noEmployment')} style={{ marginBottom: 12 }} /> : null}
      <Form<Values>
        form={form}
        layout="vertical"
        initialValues={{ unit: 'DAY', startPart: 'FULL', endPart: 'FULL' }}
        onValuesChange={() => preview.reset()}
      >
        <Form.Item name="leaveTypeId" label={t('request.leaveType')} rules={[{ required: true, message: t('request.leaveTypeRequired') }]}>
          <Select<UUID>
            showSearch
            optionFilterProp="label"
            options={leaveTypes.map((x) => ({ value: x.id, label: `${x.code} – ${x.label}` }))}
          />
        </Form.Item>
        {type ? (
          <Space size={4} wrap style={{ marginBottom: 12 }} data-testid="leave-type-rules">
            <Tag color={type.tracksBalance ? 'blue' : 'green'}>
              {type.tracksBalance ? t('request.rules.deducts') : t('request.rules.noBalance')}
            </Tag>
            {type.countingBasis === 'CALENDAR_DAY' ? <Tag>{t('request.rules.calendarDays')}</Tag> : null}
            {type.maxDaysPerRequest ? <Tag>{t('request.rules.maxPerRequest', { n: qty(type.maxDaysPerRequest) })}</Tag> : null}
            {type.requiresAttachment ? <Tag color="orange">{t('request.rules.attachment')}</Tag> : null}
            {type.requiresSiClaimData ? <Tag color="purple">{t('request.rules.siClaim')}</Tag> : null}
          </Space>
        ) : null}
        {units.length > 1 ? (
          <Form.Item name="unit" label={t('request.unit')}>
            <Radio.Group optionType="button" options={units.map((u) => ({ value: u, label: t(`request.units.${u}`) }))} />
          </Form.Item>
        ) : null}
        <Space wrap>
          <Form.Item
            name="startDate"
            label={unit === 'HOUR' ? t('request.date') : t('request.startDate')}
            rules={[{ required: true, message: t('request.startDateRequired') }]}
          >
            <DatePicker format={DATE_FORMAT} />
          </Form.Item>
          {unit === 'HALF_DAY' ? (
            <Form.Item name="startPart" label={t('request.startPart')}>
              <Select<DayPart> style={{ width: 150 }} options={PARTS.map((x) => ({ value: x, label: t(`request.parts.${x}`) }))} />
            </Form.Item>
          ) : null}
          {unit === 'HOUR' ? (
            <>
              <Form.Item name="startTime" label={t('request.startTime')} rules={[{ required: true, message: t('request.timeRequired') }]}>
                <TimePicker format="HH:mm" minuteStep={15} />
              </Form.Item>
              <Form.Item
                name="endTime"
                label={t('request.endTime')}
                dependencies={['startTime']}
                rules={[
                  { required: true, message: t('request.timeRequired') },
                  ({ getFieldValue }) => ({
                    validator: (_, v: Dayjs | null | undefined) => {
                      const s = getFieldValue('startTime') as Dayjs | null | undefined;
                      return !v || !s || v.isAfter(s) ? Promise.resolve() : Promise.reject(new Error(t('request.endTimeBeforeStart')));
                    },
                  }),
                ]}
              >
                <TimePicker format="HH:mm" minuteStep={15} />
              </Form.Item>
            </>
          ) : null}
        </Space>
        {unit !== 'HOUR' ? (
          <Space wrap>
            <Form.Item
              name="endDate"
              label={t('request.endDate')}
              dependencies={['startDate']}
              rules={[
                ({ getFieldValue }) => ({
                  validator: (_, v: Dayjs | null | undefined) => {
                    const s = getFieldValue('startDate') as Dayjs | undefined;
                    return !v || !s || !v.isBefore(s, 'day')
                      ? Promise.resolve()
                      : Promise.reject(new Error(t('request.endBeforeStart')));
                  },
                }),
              ]}
            >
              <DatePicker format={DATE_FORMAT} />
            </Form.Item>
            {unit === 'HALF_DAY' ? (
              <Form.Item name="endPart" label={t('request.endPart')}>
                <Select<DayPart> style={{ width: 150 }} options={PARTS.map((x) => ({ value: x, label: t(`request.parts.${x}`) }))} />
              </Form.Item>
            ) : null}
          </Space>
        ) : (
          <Typography.Paragraph type="secondary">{t('request.hoursHint')}</Typography.Paragraph>
        )}
        <Form.Item name="reason" label={t('request.reason')}>
          <Input.TextArea rows={3} maxLength={1000} />
        </Form.Item>
        <Form.Item
          name="attachmentDocumentIds"
          label={t('request.attachments')}
          extra={t('request.attachmentsHint')}
          rules={type?.requiresAttachment ? [{ required: true, type: 'array', min: 1, message: t('request.attachmentRequired') }] : undefined}
        >
          <LeaveAttachmentsField employmentId={employmentId} />
        </Form.Item>
        {type?.requiresSiClaimData ? (
          <>
            <Typography.Title level={5}>{t('request.siTitle')}</Typography.Title>
            <SiClaimFields prefix={['si']} category={type.category} />
          </>
        ) : null}
      </Form>

      {preview.error ? <ProblemAlert error={preview.error} /> : null}
      {p ? (
        <div>
          <Typography.Title level={5}>{t('request.previewTitle')}</Typography.Title>
          <DescriptionList
            column={1}
            items={[
              { label: t('request.durationDays'), value: qty(p.durationDays) },
              { label: t('request.durationHours'), value: qty(p.durationHours), hideEmpty: true },
              ...Object.entries(p.available).map(([year, n]) => ({
                label: t('request.availableAfter', { year }),
                value: qty(n),
              })),
            ]}
          />
          {type && !type.tracksBalance ? (
            <Typography.Paragraph type="secondary" style={{ marginTop: 8 }}>
              {t('request.noBalanceNote')}
            </Typography.Paragraph>
          ) : null}
          {p.warnings.length > 0 ? (
            <Alert
              type="warning"
              showIcon
              style={{ marginTop: 12 }}
              message={t('request.warnings')}
              description={
                <ul style={{ margin: 0, paddingLeft: 16 }}>
                  {p.warnings.map((w) => (
                    <li key={w}>{warningText(w)}</li>
                  ))}
                </ul>
              }
            />
          ) : null}
        </div>
      ) : null}
    </FormDrawer>
  );
}
