import { useMemo, useState } from 'react';
import { Select, type SelectProps } from 'antd';
import { useQuery } from '@tanstack/react-query';
import { useTranslation } from 'react-i18next';
import type { UUID } from '@/shared/api';
import { UnknownRef } from '@/shared/components';
import { formatDate, localizedName } from '@/shared/format';
import {
  legalEntityLabel,
  lookupApi,
  useCostCentres,
  useEmployeeCategories,
  useGrades,
  useLegalEntities,
  useLocations,
  useOrgUnits,
  usePayComponents,
  usePayFormulas,
  usePayGroupsLookup,
  usePayPeriods,
} from './lookups';
import { PAY_NS } from './i18n';

/** Ant `Select`s bound to Core / People lookups, usable directly as `Form.Item` children (value/onChange injected). */
type Base<V = string> = Omit<SelectProps<V>, 'options' | 'loading'>;

const common = { showSearch: true, optionFilterProp: 'label', allowClear: true } as const;

export function LegalEntitySelect(props: Base<UUID>) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  const options = (q.data ?? []).map((le) => ({ value: le.id, label: legalEntityLabel(le, i18n.language) }));
  return <Select<UUID> {...common} loading={q.isLoading} options={options} {...props} />;
}

/** The label of a legal entity id, from the cached lookup. */
export function LegalEntityName({ id }: { id: UUID | null | undefined }) {
  const { i18n } = useTranslation();
  const q = useLegalEntities();
  if (!id) return null;
  const le = q.data?.find((x) => x.id === id);
  return <>{le ? legalEntityLabel(le, i18n.language) : q.isPending ? null : <UnknownRef />}</>;
}

export function LocationSelect({ legalEntityId, ...props }: Base<UUID> & { legalEntityId?: UUID | null }) {
  const q = useLocations();
  const options = (q.data ?? [])
    .filter((l) => !legalEntityId || l.legalEntityId === legalEntityId)
    .map((l) => ({ value: l.id, label: l.current?.name ? `${l.code} – ${l.current.name}` : l.code }));
  return <Select<UUID> {...common} loading={q.isLoading} options={options} {...props} />;
}

export function LocationName({ id }: { id: UUID | null | undefined }) {
  const q = useLocations();
  if (!id) return null;
  const l = q.data?.find((x) => x.id === id);
  return <>{l ? (l.current?.name ? `${l.code} – ${l.current.name}` : l.code) : q.isPending ? null : <UnknownRef />}</>;
}

/** Value: the category `code` (pay-group rules match by code). */
export function EmployeeCategorySelect(props: Base<string>) {
  const { i18n } = useTranslation();
  const q = useEmployeeCategories();
  const options = (q.data ?? [])
    .filter((c) => c.active)
    .map((c) => ({ value: c.code, label: `${c.code} – ${localizedName(c, i18n.language)}` }));
  return <Select<string> {...common} loading={q.isLoading} options={options} {...props} />;
}

/** Searches user accounts (GET /core/users) as the user types. The value is a user account id. */
export function UserSelect(props: Base<UUID>) {
  const { t } = useTranslation(PAY_NS);
  const [q, setQ] = useState('');
  const query = useQuery({
    queryKey: ['pay', 'lookup', 'user-search', q],
    queryFn: () => lookupApi.users(q || undefined),
    staleTime: 30_000,
  });
  const options = useMemo(
    () =>
      (query.data?.items ?? []).map((u) => ({
        value: u.id,
        label: u.displayName ? `${u.displayName} (${u.login})` : u.login,
      })),
    [query.data],
  );
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={query.isFetching}
      placeholder={t('picker.searchUser')}
      options={options}
      {...props}
    />
  );
}

/** Searches employees (GET /people/employees, scoped by the backend). The value is an `employmentId`. */
export function EmployeeSelect({ legalEntityId, ...props }: Base<UUID> & { legalEntityId?: UUID | null }) {
  const { t } = useTranslation(PAY_NS);
  const [q, setQ] = useState('');
  const query = useQuery({
    queryKey: ['pay', 'lookup', 'employee-search', q, legalEntityId ?? ''],
    queryFn: () => lookupApi.employees({ q: q || undefined, legalEntityId: legalEntityId ?? undefined, size: 20 }),
    staleTime: 30_000,
  });
  const options = useMemo(
    () => (query.data?.items ?? []).map((e) => ({ value: e.employmentId, label: `${e.employeeNo} – ${e.fullName}` })),
    [query.data],
  );
  return (
    <Select<UUID>
      showSearch
      allowClear
      filterOption={false}
      onSearch={setQ}
      loading={query.isFetching}
      placeholder={t('picker.searchEmployee')}
      options={options}
      {...props}
    />
  );
}

/** Payroll formulas; value: the formula id. */
export function FormulaSelect(props: Base<UUID>) {
  const q = usePayFormulas();
  const options = (q.data ?? [])
    .filter((f) => f.status === 'ACTIVE' || f.id === props.value)
    .map((f) => ({ value: f.id, label: `${f.code} – ${f.name}` }));
  return <Select<UUID> {...common} loading={q.isLoading} options={options} {...props} />;
}

/** The display name of a user account (GET /core/users/{id}); a neutral text, never the id, when it cannot be read. */
export function UserName({ id }: { id: UUID | null | undefined }) {
  const q = useQuery({
    queryKey: ['pay', 'lookup', 'user', id ?? ''],
    queryFn: () => lookupApi.user(id ?? ''),
    enabled: !!id,
    staleTime: 10 * 60_000,
    retry: false,
  });
  if (!id) return null;
  const u = q.data;
  return <>{u ? (u.displayName ? `${u.displayName} (${u.login})` : u.login) : q.isPending ? null : <UnknownRef />}</>;
}

export function GradeSelect(props: Base<UUID>) {
  const q = useGrades();
  const options = (q.data ?? [])
    .filter((g) => g.active || g.id === props.value)
    .map((g) => ({ value: g.id, label: `${g.code} – ${g.name}` }));
  return <Select<UUID> {...common} loading={q.isLoading} options={options} {...props} />;
}

export function GradeName({ id }: { id: UUID | null | undefined }) {
  const q = useGrades();
  if (!id) return null;
  const g = q.data?.find((x) => x.id === id);
  return <>{g ? `${g.code} – ${g.name}` : q.isPending ? null : <UnknownRef />}</>;
}

/** Pay components; `valueKind` picks the value: the id (default) or the code. */
export function PayComponentSelect({ valueKind = 'id', types, ...props }: Base<string> & { valueKind?: 'id' | 'code'; types?: string[] }) {
  const { i18n } = useTranslation();
  const q = usePayComponents();
  const options = (q.data ?? [])
    .filter((c) => (c.status === 'ACTIVE' || c.id === props.value || c.code === props.value) && (!types || types.includes(c.type)))
    .map((c) => ({ value: valueKind === 'id' ? c.id : c.code, label: `${c.code} – ${localizedName(c, i18n.language)}` }));
  return <Select<string> {...common} loading={q.isLoading} options={options} {...props} />;
}

export function PayGroupPicker(props: Base<UUID>) {
  const { i18n } = useTranslation();
  const q = usePayGroupsLookup();
  const options = (q.data ?? [])
    .filter((g) => g.status === 'ACTIVE' || g.id === props.value)
    .map((g) => ({ value: g.id, label: `${g.code} – ${localizedName(g, i18n.language)}` }));
  return <Select<UUID> {...common} loading={q.isLoading} options={options} {...props} />;
}

/** Periods of a pay group's calendars, labelled "MM/YYYY (start – end)". */
export function PayPeriodSelect({ payGroupId, ...props }: Base<UUID> & { payGroupId?: UUID | null }) {
  const q = usePayPeriods(payGroupId ?? undefined);
  const options = (q.data ?? []).map((p) => ({
    value: p.id,
    label: `${p.periodMonth.slice(5, 7)}/${p.periodMonth.slice(0, 4)} (${formatDate(p.periodStart)} – ${formatDate(p.periodEnd)})`,
  }));
  return <Select<UUID> {...common} disabled={!payGroupId} loading={q.isLoading} options={options} {...props} />;
}

/** "CODE – Name" of a Core org unit or cost centre by id; a neutral text, never the id, when unknown. */
function NamedRef({ id, kind }: { id: UUID | null | undefined; kind: 'orgUnit' | 'costCentre' }) {
  const { i18n } = useTranslation();
  const ous = useOrgUnits();
  const ccs = useCostCentres();
  const q = kind === 'orgUnit' ? ous : ccs;
  if (!id) return null;
  const x = q.data?.find((v) => v.id === id);
  if (!x) return q.isPending ? null : <UnknownRef />;
  const name = x.name ?? localizedName(x, i18n.language);
  return <>{name ? `${x.code} – ${name}` : x.code}</>;
}

export const OrgUnitName = ({ id }: { id: UUID | null | undefined }) => <NamedRef id={id} kind="orgUnit" />;
export const CostCentreName = ({ id }: { id: UUID | null | undefined }) => <NamedRef id={id} kind="costCentre" />;
