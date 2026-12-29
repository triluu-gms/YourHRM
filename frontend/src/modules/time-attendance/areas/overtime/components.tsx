import { useState } from 'react';
import { Alert, Checkbox, DatePicker, Form, Input, List, Radio, Select, Space, Tag, TimePicker, Tooltip, Typography } from 'antd';
import dayjs, { type Dayjs } from 'dayjs';
import { useTranslation } from 'react-i18next';
import { ApiProblem, type UUID } from '@/shared/api';
import { PermissionGate } from '@/shared/auth';
import { FormDrawer, ProblemAlert, StatusTag, UnknownRef, useFeedback } from '@/shared/components';
import { DATE_FORMAT, formatNumber, ISO_DATE } from '@/shared/format';
import { DISPLAY_TIME_ZONE } from '@/shared/i18n';
import { ATT_NS, EmployeeSelect, legalEntityLabel, useLegalEntities } from '../../common';
import { AttendancePermissions as P } from '../../permissions';
import {
  COMP_CHOICES,
  CONSENT_METHODS,
  type CompChoice,
  type CreateOvertimeRequest,
  type Finding,
  type OvertimeCapWarnings,
  type OvertimeOutcome,
  type OvertimeStatus,
} from './api';
import { useChooseComp } from './queries';
import { OVERTIME_NS } from './i18n';

export const NS = OVERTIME_NS;

/** Minutes → "2,5 giờ" (hours with up to 2 decimals, vi-VN number format). */
export function useHours() {
  const { t } = useTranslation(ATT_NS);
  return (minutes: number | null | undefined) =>
    minutes === null || minutes === undefined ? '' : t('common.hours', { value: Math.round((minutes / 60) * 100) / 100 });
}

/** Local HH:mm of an instant (Asia/Ho_Chi_Minh). */
export function formatTime(instant: string | null | undefined): string {
  return instant ? dayjs(instant).tz(DISPLAY_TIME_ZONE).format('HH:mm') : '';
}

export function OvertimeStatusTag({ status }: { status: OvertimeStatus | string | null | undefined }) {
  const { t } = useTranslation(NS);
  if (!status) return null;
  return <StatusTag status={status} labels={{ [status]: t(`status.${status}`, { defaultValue: status }) }} />;
}

export function CategoryLabel({ code }: { code: string }) {
  const { t } = useTranslation(NS);
  return (
    <Space size={4}>
      <Tag>{code}</Tag>
      {t(`category.${code}`, { defaultValue: code })}
    </Space>
  );
}

export function LegalEntityName({ id }: { id: UUID | null | undefined }) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  if (!id) return null;
  const le = q.data?.find((x) => x.id === id);
  return <>{le ? legalEntityLabel(le, i18n.language) : q.isPending ? null : <UnknownRef />}</>;
}

/** Findings of a create / submit (`Finding`), BLOCK first; labels by code with the backend message as fallback. */
export function FindingsList({ findings }: { findings: Finding[] }) {
  const { t } = useTranslation(NS);
  if (findings.length === 0) return <span>{t('requests.noFindings')}</span>;
  const sorted = [...findings].sort((a, b) => (a.severity === b.severity ? 0 : a.severity === 'BLOCK' ? -1 : 1));
  return (
    <List
      size="small"
      dataSource={sorted}
      renderItem={(f) => (
        <List.Item>
          <Space>
            <Tag color={f.severity === 'BLOCK' ? 'red' : 'gold'}>{t(`severity.${f.severity}`)}</Tag>
            <span>{t(`finding.${f.code}`, { defaultValue: f.message })}</span>
          </Space>
        </List.Item>
      )}
    />
  );
}

/** Findings carried by a 422 of submit / create (`problem.findings`). */
export function findingsOf(error: unknown): Finding[] {
  if (error instanceof ApiProblem && Array.isArray(error.problem.findings)) return error.problem.findings as Finding[];
  return [];
}

// ------------------------------------------------------------------------------------------------ create drawer

interface CreateForm {
  employmentIds: UUID[];
  workDate: Dayjs;
  startTime: Dayjs;
  endTime: Dayjs;
  reason?: string;
  consent?: boolean;
  consentMethod?: string;
  submit?: boolean;
  capOverrideReason?: string;
}

/** Create one request per employment (single or a manager's group request, BR-ATT-040); optional submit at once. */
export function CreateOvertimeDrawer({
  open,
  employmentId,
  onClose,
  submit,
  pending,
  error,
}: {
  open: boolean;
  employmentId?: UUID;
  onClose: () => void;
  submit: (body: CreateOvertimeRequest) => Promise<OvertimeOutcome[]>;
  pending?: boolean;
  error?: unknown;
}) {
  const { t } = useTranslation(NS);
  const { t: tc } = useTranslation();
  const [form] = Form.useForm<CreateForm>();
  const consent = Form.useWatch('consent', form);

  const onSubmit = async () => {
    const v = await form.validateFields().catch(() => null);
    if (!v) return;
    try {
      await submit({
        employmentIds: v.employmentIds,
        workDate: v.workDate.format(ISO_DATE),
        startTime: v.startTime.format('HH:mm'),
        endTime: v.endTime.format('HH:mm'),
        reason: v.reason || null,
        consent: !!v.consent,
        consentMethod: v.consent ? ((v.consentMethod as CreateOvertimeRequest['consentMethod']) ?? null) : null,
        submit: !!v.submit,
        capOverrideReason: v.capOverrideReason || null,
      });
      onClose();
    } catch {
      // shown through `error`
    }
  };

  return (
    <FormDrawer open={open} onClose={onClose} title={t('requests.createTitle')} onSubmit={() => void onSubmit()} submitting={pending} error={error}>
      <Form<CreateForm>
        form={form}
        layout="vertical"
        preserve={false}
        initialValues={{ employmentIds: employmentId ? [employmentId] : [], workDate: dayjs(), consent: false, submit: false }}
      >
        <Form.Item name="employmentIds" label={t('field.employees')} rules={[{ required: true, message: tc('common.required') }]}>
          <EmployeeSelect mode="multiple" aria-label={t('field.employees')} />
        </Form.Item>
        <Form.Item name="workDate" label={t('field.workDate')} rules={[{ required: true, message: tc('common.required') }]}>
          <DatePicker format={DATE_FORMAT} style={{ width: '100%' }} aria-label={t('field.workDate')} />
        </Form.Item>
        <Space style={{ display: 'flex' }} align="start">
          <Form.Item name="startTime" label={t('field.startTime')} rules={[{ required: true, message: tc('common.required') }]}>
            <TimePicker format="HH:mm" minuteStep={5} aria-label={t('field.startTime')} />
          </Form.Item>
          <Form.Item name="endTime" label={t('field.endTime')} rules={[{ required: true, message: tc('common.required') }]}>
            <TimePicker format="HH:mm" minuteStep={5} aria-label={t('field.endTime')} />
          </Form.Item>
        </Space>
        <Form.Item name="reason" label={t('field.reason')}>
          <Input.TextArea rows={2} maxLength={500} />
        </Form.Item>
        <Form.Item name="consent" valuePropName="checked">
          <Checkbox>{t('field.consent')}</Checkbox>
        </Form.Item>
        {consent ? (
          <Form.Item name="consentMethod" label={t('field.consentMethod')} rules={[{ required: true, message: tc('common.required') }]}>
            <Select aria-label={t('field.consentMethod')} options={CONSENT_METHODS.map((m) => ({ value: m, label: t(`consentMethod.${m}`) }))} />
          </Form.Item>
        ) : null}
        <Form.Item name="submit" valuePropName="checked">
          <Checkbox>{t('field.submitNow')}</Checkbox>
        </Form.Item>
        <PermissionGate anyOf={P.OVERTIME_CAP_OVERRIDE}>
          <Form.Item name="capOverrideReason" label={t('field.capOverrideReason')} extra={t('field.capOverrideHint')}>
            <Input.TextArea rows={2} maxLength={500} />
          </Form.Item>
        </PermissionGate>
        {findingsOf(error).length > 0 ? (
          <Alert type="warning" showIcon message={t('detail.findings')} description={<FindingsList findings={findingsOf(error)} />} />
        ) : null}
      </Form>
    </FormDrawer>
  );
}

/** Controlled date range of a list page; default = current month. */
export function useMonthRange() {
  const [range, setRange] = useState<[Dayjs, Dayjs]>([dayjs().startOf('month'), dayjs().endOf('month')]);
  return {
    range,
    setRange,
    params: { from: range[0].format(ISO_DATE), to: range[1].format(ISO_DATE) },
  };
}

export const hoursNumber = (minutes: number) => formatNumber(Math.round((minutes / 60) * 100) / 100);

// Dev3 ta-p2 (BR-ATT-043 / 050)

/** Where a request comes from: requested in advance or detected from punches (BR-ATT-043). */
export function SourceTag({ source }: { source?: string | null }) {
  const { t } = useTranslation(NS);
  if (!source) return null;
  return <Tag color={source === 'DETECTED' ? 'geekblue' : 'default'}>{t(`source.${source}`, { defaultValue: source })}</Tag>;
}

/** Overtime pay or time off in lieu (BR-ATT-050). */
export function CompChoiceTag({ choice }: { choice?: string | null }) {
  const { t } = useTranslation(NS);
  if (!choice) return null;
  return <Tag color={choice === 'TOIL' ? 'cyan' : 'default'}>{t(`compChoice.${choice}`, { defaultValue: choice })}</Tag>;
}

/**
 * PAY / TOIL of a request while it is DRAFT or PENDING (BR-ATT-050); read-only afterwards. {@code self}: the ESS
 * endpoint (the employee's own request).
 */
export function CompChoiceSelector({
  request,
  self = false,
  editable = true,
}: {
  request: { id: UUID; status: string; compChoice?: CompChoice | null };
  self?: boolean;
  editable?: boolean;
}) {
  const { t } = useTranslation(NS);
  const fb = useFeedback();
  const choose = useChooseComp(request.id, self);
  const open = editable && (request.status === 'DRAFT' || request.status === 'PENDING');
  const value = (request.compChoice ?? 'PAY') as CompChoice;
  if (!open) return <CompChoiceTag choice={value} />;
  return (
    <Space direction="vertical" size={4}>
      <Radio.Group
        aria-label={t('detail.chooseComp')}
        value={value}
        disabled={choose.isPending}
        onChange={(e) => {
          choose.mutate(e.target.value as CompChoice, { onSuccess: () => fb.done(t('detail.compSaved')) });
        }}
      >
        {COMP_CHOICES.map((c) => (
          <Radio key={c} value={c}>
            {t(`compChoice.${c}`)}
          </Radio>
        ))}
      </Radio.Group>
      <Typography.Text type="secondary">{t('detail.compHint')}</Typography.Text>
      {choose.error ? <ProblemAlert error={choose.error} /> : null}
    </Space>
  );
}

// Dev3 ta-p2-r2 (D-ta-dev3-05): cap warnings on detected drafts (read-only, never blocks)

/** Label of a cap finding: the codes this round added first, then the shared finding labels, then the backend text. */
function useCapFindingLabel() {
  const { t } = useTranslation(NS);
  return (f: Finding) =>
    t(`capWarnings.finding.${f.code}`, { defaultValue: t(`finding.${f.code}`, { defaultValue: f.message }) });
}

/** One tag summarising the cap check of a draft, the findings in its tooltip. */
export function CapWarningsTag({ warnings }: { warnings?: OvertimeCapWarnings | null }) {
  const { t } = useTranslation(NS);
  const label = useCapFindingLabel();
  if (!warnings) return null;
  if (warnings.findings.length === 0) return <Tag color="green">{t('capWarnings.ok')}</Tag>;
  const tag = (
    <Tag color={warnings.wouldBlock ? 'red' : 'gold'}>{warnings.wouldBlock ? t('capWarnings.block') : t('capWarnings.warn')}</Tag>
  );
  return (
    <Space direction="vertical" size={0}>
      <Tooltip title={warnings.findings.map(label).join(' ')}>{tag}</Tooltip>
      {warnings.findings.map((f) => (
        <Typography.Text key={f.code} type={f.severity === 'BLOCK' ? 'danger' : 'warning'} style={{ fontSize: 12 }}>
          {label(f)}
        </Typography.Text>
      ))}
    </Space>
  );
}

/** The cap check of one draft as an alert (detail page); nothing when within limits. */
export function CapWarningsAlert({ warnings }: { warnings?: OvertimeCapWarnings | null }) {
  const { t } = useTranslation(NS);
  const label = useCapFindingLabel();
  if (!warnings || warnings.findings.length === 0) return null;
  return (
    <Alert
      type={warnings.wouldBlock ? 'error' : 'warning'}
      showIcon
      style={{ marginBottom: 16 }}
      message={t('capWarnings.title')}
      description={
        <Space direction="vertical">
          <Typography.Text type="secondary">{t('capWarnings.hint')}</Typography.Text>
          <List
            size="small"
            dataSource={warnings.findings}
            renderItem={(f) => (
              <List.Item>
                <Space>
                  <Tag color={f.severity === 'BLOCK' ? 'red' : 'gold'}>{t(`severity.${f.severity}`)}</Tag>
                  <span>{label(f)}</span>
                </Space>
              </List.Item>
            )}
          />
        </Space>
      }
    />
  );
}
// end Dev3 ta-p2-r2
