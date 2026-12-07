import { useState } from 'react';
import { Select, type SelectProps } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { Link } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { http, saveBlob, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { useMe } from '@/shared/auth';
import { PAY_NS } from './i18n';

/**
 * Lookups shared by the payment-output, loan and ESS areas (wave 3): approved runs, the payer bank accounts of a legal
 * entity, the caller's own employments, and the signed download links Core documents come back as.
 */

// ------------------------------------------------------------------------------------------------ runs

/** The fields of `RunService.RunView` the output screens need. */
export interface RunLookup {
  id: UUID;
  runNo: string;
  payGroupId: UUID;
  legalEntityId: UUID;
  periodMonth: ISODate;
  runType: string;
  status: string;
  paymentDate?: ISODate | null;
}

/** Runs whose results are approved: the only ones with payslips, bank files and GL journals. */
export const APPROVED_RUN_STATUSES = ['APPROVED', 'PAID', 'CLOSED'];

export const usePayRunsLookup = () =>
  useQuery({
    queryKey: ['pay', 'runs', 'lookup'] as const,
    queryFn: () => http.get<RunLookup[]>('/payroll/runs'),
    staleTime: 30_000,
  });

export const runMonth = (iso: string) => `${iso.slice(5, 7)}/${iso.slice(0, 4)}`;

/** Approved (or paid / closed) runs, newest first; value: the run id. */
export function ApprovedRunSelect(props: Omit<SelectProps<UUID>, 'options' | 'loading'>) {
  const { t } = useTranslation(PAY_NS);
  const q = usePayRunsLookup();
  const options = (q.data ?? [])
    .filter((r) => APPROVED_RUN_STATUSES.includes(r.status))
    .sort((a, b) => b.periodMonth.localeCompare(a.periodMonth) || b.runNo.localeCompare(a.runNo))
    .map((r) => ({
      value: r.id,
      label: `${r.runNo} · ${runMonth(r.periodMonth)} · ${t(`runType.${r.runType}`, { defaultValue: r.runType })} · ${t(`runStatus.${r.status}`, { defaultValue: r.status })}`,
    }));
  return <Select<UUID> showSearch optionFilterProp="label" loading={q.isLoading} options={options} {...props} />;
}

/** The run picked on an output screen; defaults to the newest approved run. */
export function useApprovedRunChoice(): { runId?: UUID; run?: RunLookup; setRunId: (id: UUID | undefined) => void; loaded: boolean } {
  const q = usePayRunsLookup();
  const [picked, setPicked] = useState<UUID | undefined>();
  const approved = (q.data ?? [])
    .filter((r) => APPROVED_RUN_STATUSES.includes(r.status))
    .sort((a, b) => b.periodMonth.localeCompare(a.periodMonth) || b.runNo.localeCompare(a.runNo));
  const run = approved.find((r) => r.id === picked) ?? (picked === undefined ? approved[0] : undefined);
  return { runId: run?.id, run, setRunId: setPicked, loaded: !q.isLoading };
}

// ------------------------------------------------------------------------------------------------ payer accounts

/** Core `LegalEntityBankAccountService.AccountView` (masked: last 4 digits only). */
export interface PayerAccountLookup {
  id: UUID;
  bankCode: string;
  bankShortName?: string | null;
  accountNoLast4: string;
  accountName?: string | null;
  isDefault: boolean;
  status: string;
}

export const usePayerAccounts = (legalEntityId: UUID | null | undefined) =>
  useQuery({
    queryKey: ['pay', 'lookup', 'payer-accounts', legalEntityId ?? ''] as const,
    queryFn: () => http.get<PayerAccountLookup[]>(`/core/legal-entities/${legalEntityId}/bank-accounts`),
    enabled: !!legalEntityId,
    staleTime: 5 * 60_000,
  });

export function PayerAccountSelect({ legalEntityId, ...props }: Omit<SelectProps<UUID>, 'options' | 'loading'> & { legalEntityId?: UUID | null }) {
  const q = usePayerAccounts(legalEntityId);
  const options = (q.data ?? [])
    .filter((a) => a.status === 'ACTIVE' || a.id === props.value)
    .map((a) => ({ value: a.id, label: `${a.bankShortName ?? a.bankCode} ••••${a.accountNoLast4}${a.accountName ? ` – ${a.accountName}` : ''}` }));
  return (
    <Select<UUID>
      allowClear
      loading={q.isLoading}
      options={options}
      notFoundContent={q.isLoading || !legalEntityId ? undefined : <NoPayerAccount legalEntityId={legalEntityId} />}
      {...props}
    />
  );
}

/** FE-BUG-031: an empty payer list points to where accounts are kept (Core legal entity page, US-CORE-005). */
function NoPayerAccount({ legalEntityId }: { legalEntityId: UUID }) {
  const { t } = useTranslation(PAY_NS);
  return (
    <div style={{ padding: 8 }}>
      <div>{t('picker.noPayerAccount')}</div>
      <Link to="/core/legal-entities/$legalEntityId" params={{ legalEntityId }} target="_blank">
        {t('picker.addPayerAccount')}
      </Link>
    </div>
  );
}

// ------------------------------------------------------------------------------------------------ own employments

/** People `EssService.MyEmployment` reduced to its employment reference. */
interface MyEmploymentRow {
  employment: { employmentId: UUID; employeeNo: string; legalEntityId?: UUID | null; status: string; hireDate?: ISODate | null };
}

export interface OwnEmployment {
  employmentId: UUID;
  employeeNo?: string;
  status?: string;
}

/**
 * The caller's employments for the payroll ESS pages (their APIs take an explicit `employmentId`, SELF scope): from
 * People's `/me/employments`, else the employment linked to the user account.
 */
export function useOwnEmployments(): { employments: OwnEmployment[]; ready: boolean } {
  const me = useMe();
  const q = useQuery({
    queryKey: ['pay', 'lookup', 'my-employments'] as const,
    queryFn: () => http.get<MyEmploymentRow[]>('/people/me/employments'),
    staleTime: 5 * 60_000,
    retry: false,
  });
  const fromPeople = (q.data ?? []).map((e) => ({
    employmentId: e.employment.employmentId,
    employeeNo: e.employment.employeeNo,
    status: e.employment.status,
  }));
  const linked = me.user.employmentId;
  const employments = fromPeople.length > 0 ? fromPeople : linked ? [{ employmentId: linked }] : [];
  return { employments, ready: !q.isLoading };
}

// ------------------------------------------------------------------------------------------------ downloads

/** `core.api.Documents.DownloadLink`: a signed URL valid for a few minutes. */
export interface DownloadLink {
  url: string;
  expiresAt?: ISOInstant | null;
  fileName?: string | null;
}

/** Opens a signed document link in a new tab (PDFs). */
export function openLink(link: DownloadLink) {
  window.open(link.url, '_blank', 'noopener');
}

/** Saves a binary answer under the server's file name (else the fallback). */
export async function downloadTo(path: string, fallback: string, params?: Record<string, string | undefined>) {
  const { blob, fileName } = await http.download(path, { params });
  saveBlob(blob, fileName ?? fallback);
}
