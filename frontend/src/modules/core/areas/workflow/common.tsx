import { Select, Space, Typography } from 'antd';
import { useState } from 'react';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { StatusTag } from '@/shared/components';
import { formatDate, formatDateTime, localizedName } from '@/shared/format';
import { useUserSearch } from './queries';
import { useRoles } from '../access/queries';
import type { Summary, UserRef } from './api';
import './i18n';

/** Bilingual process name of a task / request row. */
export function processName(row: { processNameVi: string; processNameEn?: string | null }, language: string): string {
  return localizedName({ nameVi: row.processNameVi, nameEn: row.processNameEn }, language);
}

const UUID_RE = /^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$/i;

function formatSummaryValue(value: unknown, yesNo: [string, string]): string {
  if (value === null || value === undefined || value === '') return '—';
  if (typeof value === 'boolean') return value ? yesNo[0] : yesNo[1];
  if (typeof value === 'number') return new Intl.NumberFormat('vi-VN').format(value);
  if (typeof value === 'string') {
    // a month "2026-11" reads "11/2026"
    if (/^\d{4}-\d{2}$/.test(value)) return `${value.slice(5, 7)}/${value.slice(0, 4)}`;
    if (/^\d{4}-\d{2}-\d{2}$/.test(value)) return formatDate(value);
    if (/^\d{4}-\d{2}-\d{2}T\d{2}:\d{2}/.test(value)) return formatDateTime(value);
    return value;
  }
  if (Array.isArray(value)) return value.map((v) => formatSummaryValue(v, yesNo)).join(', ');
  return JSON.stringify(value);
}

/** "payGroupCode" → "Pay group code": the fallback label of a summary key without a translation. */
function humanizeKey(key: string): string {
  const words = key.replace(/([a-z0-9])([A-Z])/g, '$1 $2').replace(/[_-]+/g, ' ').toLowerCase();
  return words.charAt(0).toUpperCase() + words.slice(1);
}

/** Who a request is about, "NV00020 – Lê Kiểm Thử", from the `employeeNo` / `employeeName` summary keys (FE-BUG-009). */
function employeeOf(summary: Summary | null | undefined): string | null {
  const no = typeof summary?.employeeNo === 'string' ? summary.employeeNo : null;
  const name = typeof summary?.employeeName === 'string' ? summary.employeeName : null;
  if (!no && !name) return null;
  return [no, name].filter(Boolean).join(' – ');
}

/**
 * Who or what a request is about: the employee, else the module's `subjectLabel` (a payroll run approval: "SGN_MONTHLY
 * – Lương tháng … · 11/2026", FE-BUG-037).
 */
export function summaryEmployee(summary: Summary | null | undefined): string | null {
  const employee = employeeOf(summary);
  if (employee) return employee;
  const label = summary?.subjectLabel;
  return typeof label === 'string' && label.trim() !== '' ? label.trim() : null;
}

/** Keys already told by `subjectLabel`; the compact cell leaves them out when the subject has its own column. */
const SUBJECT_PARTS = new Set(['subjectLabel', 'payGroupCode', 'payGroupName', 'period', 'periodLabel']);

/** Translated label and formatted value of the summary entries, the employee keys merged into one first entry. */
function useSummaryEntries(
  summary: Summary | null | undefined,
  compact: boolean,
  withEmployee = true,
): { key: string; label: string; value: string }[] {
  const { t, i18n } = useTranslation('core-workflow');
  const { t: tc } = useTranslation();
  const yesNo: [string, string] = [tc('common.yes'), tc('common.no')];
  const out: { key: string; label: string; value: string }[] = [];
  const employee = employeeOf(summary);
  const subject = employee ? null : summaryEmployee(summary);
  if (employee && withEmployee) out.push({ key: 'employee', label: t('summaryKey.employee'), value: employee });
  if (subject && withEmployee) out.push({ key: 'subjectLabel', label: t('summaryKey.subjectLabel'), value: subject });
  const hasPeriodLabel = typeof summary?.periodLabel === 'string';
  for (const [k, v] of Object.entries(summary ?? {})) {
    if (employee && (k === 'employeeNo' || k === 'employeeName')) continue;
    if (k === 'subjectLabel') continue;
    if (k === 'period' && hasPeriodLabel) continue;
    if (subject && !withEmployee && SUBJECT_PARTS.has(k)) continue;
    // ids say nothing to an approver; the detail page keeps them
    if (compact && typeof v === 'string' && UUID_RE.test(v)) continue;
    const valueKey = typeof v === 'string' ? `summaryValue.${k}.${v}` : null;
    const value = valueKey && i18n.exists(valueKey, { ns: 'core-workflow' }) ? t(valueKey) : formatSummaryValue(v, yesNo);
    out.push({ key: k, label: t(`summaryKey.${k}`, { defaultValue: humanizeKey(k) }), value });
  }
  return out;
}

/** Summary keys an approver must not miss (e.g. a support grant that lets the operator view as users). */
const WARNING_KEYS = new Set(['impersonation']);

/** Renders the request `summary` map (module-defined key/value pairs) as compact, labelled lines. */
export function SummaryCell({
  summary,
  max = 4,
  withEmployee = true,
}: {
  summary: Summary | null | undefined;
  max?: number;
  /** False where the employee has its own column. */
  withEmployee?: boolean;
}) {
  const entries = useSummaryEntries(summary, true, withEmployee);
  if (entries.length === 0) return <Typography.Text type="secondary">—</Typography.Text>;
  const shown = entries.slice(0, max);
  return (
    <div style={{ display: 'flex', flexDirection: 'column', gap: 2, maxWidth: 360 }}>
      {shown.map((e) => (
        <Typography.Text key={e.key} ellipsis style={{ fontSize: 13 }}>
          <Typography.Text type="secondary">{e.label}: </Typography.Text>
          {WARNING_KEYS.has(e.key) ? <Typography.Text type="danger" strong>{e.value}</Typography.Text> : e.value}
        </Typography.Text>
      ))}
      {entries.length > max ? <Typography.Text type="secondary">+{entries.length - max}</Typography.Text> : null}
    </div>
  );
}

/** Full labelled table of a summary map (detail page). */
export function SummaryList({ summary }: { summary: Summary | null | undefined }) {
  const entries = useSummaryEntries(summary, false);
  if (entries.length === 0) return <Typography.Text type="secondary">—</Typography.Text>;
  return (
    <dl style={{ display: 'grid', gridTemplateColumns: 'max-content 1fr', columnGap: 16, rowGap: 4, margin: 0 }}>
      {entries.map((e) => (
        <div key={e.key} style={{ display: 'contents' }}>
          <dt style={{ color: 'rgba(0,0,0,.45)' }}>{e.label}</dt>
          <dd style={{ margin: 0, wordBreak: 'break-word' }}>
            {WARNING_KEYS.has(e.key) ? <Typography.Text type="danger" strong>{e.value}</Typography.Text> : e.value}
          </dd>
        </div>
      ))}
    </dl>
  );
}

/**
 * Summary keys that carry a human-readable name of the subject record, best first. The owning module writes them
 * when it starts the request (`WorkflowService.StartRequest.summary`, e.g. `employeeName` / `employeeNo`).
 */
const SUBJECT_NAME_KEYS = [
  'employeeName',
  'personName',
  'candidateName',
  'subjectName',
  'subjectLabel',
  'fullName',
  'name',
  'title',
  'employeeNo',
  'code',
] as const;

/** The subject's display name taken from the request summary, or `null` when the summary carries none. */
export function subjectName(summary: Summary | null | undefined): string | null {
  for (const key of SUBJECT_NAME_KEYS) {
    const value = summary?.[key];
    if (typeof value === 'string' && value.trim() !== '') return value.trim();
    if (typeof value === 'number') return String(value);
  }
  return null;
}

/**
 * The record a request is about: its name from the summary with the record type as a hint, never the raw id.
 * Renders nothing when the request has no subject.
 */
export function SubjectLabel({
  subjectType,
  summary,
}: {
  subjectType?: string | null;
  subjectId?: UUID | null;
  summary: Summary | null | undefined;
}) {
  const { t } = useTranslation('core-workflow');
  if (!subjectType) return null;
  const typeLabel = t(`subjectType.${subjectType}`, { defaultValue: subjectType });
  const name = subjectName(summary);
  const body = (
    <span data-testid="subject">
      <Space size={6} wrap>
        {name ? <Typography.Text>{name}</Typography.Text> : null}
        <Typography.Text type="secondary">{typeLabel}</Typography.Text>
      </Space>
    </span>
  );
  return body;
}

/** Instance / task / callback status with the workflow-specific labels on top of the common ones. */
export function WorkflowStatusTag({ status }: { status: string | null | undefined }) {
  const { t, i18n } = useTranslation('core-workflow');
  if (!status) return null;
  const key = `status.${status}`;
  const labels = i18n.exists(key, { ns: 'core-workflow' }) ? { [status]: t(key) } : undefined;
  return <StatusTag status={status} labels={labels} />;
}

/** Translated workflow status (own `status.<CODE>`, else the common one), falling back to the code. */
export function useWorkflowStatusLabel() {
  const { t, i18n } = useTranslation('core-workflow');
  const { t: tc } = useTranslation();
  return (status: string) =>
    i18n.exists(`status.${status}`, { ns: 'core-workflow' }) ? t(`status.${status}`) : tc(`status.${status}`, { defaultValue: status });
}

/** Translated channel of a trail entry (WEB, API, SYSTEM…). */
export function useChannelLabel() {
  const { t } = useTranslation('core-workflow');
  return (channel: string) => t(`channel.${channel}`, { defaultValue: channel });
}

/**
 * The approver-chain note the resolver writes in English (`ApproverChainResolver`: "LINE_MANAGER: manager of the
 * request's unit…; nobody found; fallback LE_HR_ADMIN"), translated part by part; an unknown part stays as written.
 */
export function useChainReason() {
  const { t, i18n } = useTranslation('core-workflow');
  const roles = useRoles();
  const role = (code: string) => {
    const r = roles.data?.find((x) => x.code === code);
    return r ? localizedName(r, i18n.language) : code;
  };
  const RULES: [RegExp, (m: RegExpMatchArray) => string][] = [
    [/^manager of the request's unit or nearest ancestor$/, () => t('reason.managerOfUnit')],
    [/^no manager above the org unit$/, () => t('reason.noManager')],
    [/^fewer than (\d+) managers above$/, (m) => t('reason.fewerManagers', { n: m[1] })],
    [/^(\d+) level\(s\) up$/, (m) => t('reason.levelsUp', { n: m[1] })],
    [/^manager of unit .+$/, () => t('reason.managerOfNamedUnit')],
    [/^holders of (\S+) covering the request$/, (m) => t('reason.roleHolders', { role: role(m[1] ?? '') })],
    [/^named user$/, () => t('reason.namedUser')],
    [/^the requester picked nobody$/, () => t('reason.pickedNobody')],
    [/^picked user is not a (\S+) covering the request$/, (m) => t('reason.pickedNotInRole', { role: role(m[1] ?? '') })],
    [/^picked by the requester$/, () => t('reason.pickedByRequester')],
    [/^field (\S+) is empty$/, () => t('reason.fieldEmpty')],
    [/^request field (\S+)$/, () => t('reason.fromField')],
    [/^not available in Phase 1/, () => t('reason.notAvailable')],
    [/^nobody found$/, () => t('reason.nobodyFound')],
    [/^only the requester \/ subject or inactive users/, () => t('reason.onlyExcluded')],
    [/^fallback (\S+)$/, (m) => t('reason.fallback', { rule: t(`fallback.${m[1]}`, { defaultValue: m[1] }) })],
    [/^same approver as the previous step$/, () => t('reason.sameAsPrevious')],
    [/^the requester is an approver: self-approval$/, () => t('reason.selfApproval')],
  ];
  const part = (text: string): string => {
    const typed = /^([A-Z][A-Z_]+): (.*)$/.exec(text);
    if (typed) return `${t(`resolver.${typed[1]}`, { defaultValue: typed[1] })}: ${part(typed[2] ?? '')}`;
    for (const [re, fn] of RULES) {
      const m = re.exec(text);
      if (m) return fn(m);
    }
    return text;
  };
  return (reason: string | null | undefined) => (reason ? reason.split('; ').map(part).join('; ') : null);
}

/** Translated action label (`action.<ACTION>`), falling back to the code. */
export function useActionLabel() {
  const { t } = useTranslation('core-workflow');
  return (action: string) => t(`action.${action}`, { defaultValue: action });
}

export function userLabel(u: UserRef): string {
  return u.displayName ? `${u.displayName} (${u.login})` : u.login;
}

/** Searchable user select backed by `GET /core/users?q=`. */
export function UserPicker({
  value,
  onChange,
  id,
  placeholder,
  disabled,
}: {
  value?: UUID;
  onChange?: (value: UUID | undefined, user?: UserRef) => void;
  id?: string;
  placeholder?: string;
  disabled?: boolean;
}) {
  const { t } = useTranslation('core-workflow');
  const [q, setQ] = useState('');
  const users = useUserSearch(q);
  const options = (users.data?.items ?? []).map((u) => ({ value: u.id, label: userLabel(u), user: u }));
  return (
    <Select<UUID, { value: UUID; label: string; user: UserRef }>
      id={id}
      showSearch
      allowClear
      disabled={disabled}
      value={value}
      filterOption={false}
      onSearch={setQ}
      loading={users.isFetching}
      notFoundContent={q ? t('reassign.noUsers') : null}
      placeholder={placeholder ?? t('reassign.searchUser')}
      options={options}
      onChange={(v, option) => onChange?.(v, Array.isArray(option) ? option[0]?.user : option?.user)}
      style={{ width: '100%' }}
    />
  );
}
