import { useState } from 'react';
import { App, Select, Tag, Typography, type SelectProps } from 'antd';
import { useRouterState } from '@tanstack/react-router';
import { useTranslation } from 'react-i18next';
import { isProblem, saveBlob, type UUID } from '@/shared/api';
import { reauthenticate } from '@/shared/auth';
import { useEmployeeSearch, usePerson, useUser, useUsers } from './queries';
import { PRIVACY_NS } from './i18n';

/** Bilingual name of a record: English when the UI is English and the record has one. */
export function useBilingual() {
  const { i18n } = useTranslation();
  const en = i18n.language?.startsWith('en');
  return (vi: string | null | undefined, enText: string | null | undefined) => (en && enText ? enText : (vi ?? enText ?? ''));
}

/** A code shown through `saas-privacy:<group>.<CODE>`, the code kept in the tooltip for support. */
export function CodeLabel({ group, code, color }: { group: string; code: string | null | undefined; color?: string }) {
  const { t } = useTranslation(PRIVACY_NS);
  if (!code) return <>—</>;
  const label = t(`${group}.${code}`, { defaultValue: code });
  return color !== undefined ? (
    <Tag color={color} title={code}>
      {label}
    </Tag>
  ) : (
    <span title={code}>{label}</span>
  );
}

/** ISO-8601 period (`P10Y`, `P6M`, `P5Y6M`, `P30D`) in words; anything else is shown as is. */
export function usePeriod() {
  const { t } = useTranslation(PRIVACY_NS);
  return (iso: string | null | undefined): string => {
    if (!iso) return '—';
    const m = /^P(?:(\d+)Y)?(?:(\d+)M)?(?:(\d+)W)?(?:(\d+)D)?$/.exec(iso);
    if (!m || m.slice(1).every((x) => x === undefined)) return iso;
    const parts: string[] = [];
    if (m[1]) parts.push(t('period.years', { count: Number(m[1]) }));
    if (m[2]) parts.push(t('period.months', { count: Number(m[2]) }));
    if (m[3]) parts.push(t('period.weeks', { count: Number(m[3]) }));
    if (m[4]) parts.push(t('period.days', { count: Number(m[4]) }));
    return parts.join(' ');
  };
}

/** A data subject's name: a person through People, a candidate as a neutral label (no UUID on screen). */
export function SubjectName({ subjectType, subjectId }: { subjectType: string; subjectId: UUID }) {
  const { t } = useTranslation(PRIVACY_NS);
  const person = usePerson(subjectType === 'PERSON' ? subjectId : null);
  if (subjectType !== 'PERSON') return <span>{t('subjectType.CANDIDATE')}</span>;
  if (person.isLoading) return <Typography.Text type="secondary">…</Typography.Text>;
  return <span>{person.data?.fullName ?? t('common.unknownSubject')}</span>;
}

/** A Core user account's display name (or login); a neutral text when it cannot be read. */
export function UserName({ id }: { id: UUID | null | undefined }) {
  const { t } = useTranslation(PRIVACY_NS);
  const q = useUser(id);
  if (!id) return <>—</>;
  if (q.isLoading) return <Typography.Text type="secondary">…</Typography.Text>;
  return <span>{q.data ? (q.data.displayName ?? q.data.login) : t('common.unknownUser')}</span>;
}

/** Employee search returning the PERSON id (the data subject of People's records). */
export function PersonSelect(props: Omit<SelectProps<UUID>, 'options' | 'showSearch' | 'filterOption' | 'onSearch'>) {
  const { t } = useTranslation();
  const [q, setQ] = useState('');
  const employees = useEmployeeSearch(q);
  const seen = new Map<UUID, string>();
  for (const e of employees.data?.items ?? []) if (!seen.has(e.personId)) seen.set(e.personId, `${e.employeeNo} – ${e.fullName}`);
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={employees.isFetching}
      placeholder={t('common.searchEmployee')}
      options={[...seen].map(([value, label]) => ({ value, label }))}
      {...props}
    />
  );
}

/** Core user search (login, name or e-mail). */
export function UserSelect(props: Omit<SelectProps<UUID>, 'options' | 'showSearch' | 'filterOption' | 'onSearch'>) {
  const { t } = useTranslation(PRIVACY_NS);
  const [q, setQ] = useState('');
  const users = useUsers({ q: q || undefined, size: 20 });
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={users.isFetching}
      placeholder={t('common.searchUser')}
      options={(users.data?.items ?? []).map((u) => ({ value: u.id, label: u.displayName ? `${u.displayName} (${u.login})` : u.login }))}
      {...props}
    />
  );
}

/** Saves a `http.download` result under its server name, or a fallback. */
export async function download(fetcher: () => Promise<{ blob: Blob; fileName?: string }>, fallback: string) {
  const { blob, fileName } = await fetcher();
  saveBlob(blob, fileName ?? fallback);
}

/**
 * Handles 403 `step-up-required` (ADR-0005 §4): the action needs a fresh MFA sign-in. The user is told why and sent
 * through the BFF to Keycloak with `acr_values=step-up` (`reauthenticate`), back to the current URL to retry.
 * Returns `true` when the error was a step-up request.
 */
export function useStepUp() {
  const { t } = useTranslation(PRIVACY_NS);
  const { modal } = App.useApp();
  const href = useRouterState({ select: (s) => s.location.href });
  return (error: unknown): boolean => {
    if (!isProblem(error, 'step-up-required')) return false;
    modal.confirm({
      title: t('stepUp.title'),
      content: t('stepUp.body'),
      okText: t('stepUp.reauthenticate'),
      cancelText: t('stepUp.cancel'),
      onOk: () => reauthenticate(href, { acr: 'step-up' }),
    });
    return true;
  };
}
