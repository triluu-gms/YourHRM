import type { ReactNode } from 'react';
import { Select, type SelectProps } from 'antd';
import { queryOptions, useQuery } from '@tanstack/react-query';
import { redirect } from '@tanstack/react-router';
import type { QueryClient } from '@tanstack/react-query';
import { type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';

/**
 * The signed-in operator as the content screens see it: `GET /api/v1/platform/console` (US-SAAS-013) returns the
 * operator id and the operator-realm roles. The console slice owns the session and the login; these helpers only
 * read the roles to hide actions and guard routes (the backend's `@RequiresPlatformRole` stays authoritative).
 */
export interface ConsoleMenuItem {
  key: string;
  labelVi: string;
  labelEn: string;
  path: string;
  roles: string[];
}

export interface OperatorConsole {
  operatorId: UUID;
  roles: string[];
  menu: ConsoleMenuItem[];
}

export const operatorConsoleOptions = () =>
  queryOptions({
    queryKey: ['platform', 'console'] as const,
    queryFn: () => http.get<OperatorConsole>('/platform/console'),
    staleTime: 5 * 60_000,
  });

export function useOperator() {
  return useQuery({ ...operatorConsoleOptions(), retry: false });
}

export function hasRole(op: OperatorConsole | undefined, ...roles: string[]): boolean {
  if (!op) return false;
  return roles.length === 0 || roles.some((r) => op.roles.includes(r));
}

/** True when the signed-in operator holds ANY of the roles. */
export function useHasRole(...roles: string[]): boolean {
  return hasRole(useOperator().data, ...roles);
}

/** Renders its children only for an operator holding one of `anyOf` (buttons, tabs, cards). */
export function RoleGate({ anyOf, children, fallback = null }: { anyOf: string | string[]; children: ReactNode; fallback?: ReactNode }) {
  const allowed = useHasRole(...(Array.isArray(anyOf) ? anyOf : [anyOf]));
  return <>{allowed ? children : fallback}</>;
}

/** `beforeLoad` guard of a content route: an operator without any of the roles goes back to the console home. */
export function requirePlatformRole(...roles: string[]) {
  return async ({ context }: { context: { queryClient: QueryClient } }) => {
    const op = await context.queryClient.ensureQueryData(operatorConsoleOptions());
    if (!hasRole(op, ...roles)) throw redirect({ to: '/platform' });
  };
}

// ------------------------------------------------------------------------------------------- tenant catalogue

/** `TenantCatalogueService.TenantEntry`: one tenant of the console catalogue. */
export interface TenantEntry {
  id: UUID;
  slug: string;
  name: string;
  state: string;
  tier?: string | null;
  createdAt: ISOInstant;
  activatedAt?: ISOInstant | null;
  modules: string[];
  planCode?: string | null;
  usageMonth?: ISODate | null;
  legalEntities: number;
  billablePersons: number;
  openSupportGrants: number;
}

export const tenantCatalogueOptions = () =>
  queryOptions({
    queryKey: ['platform', 'console', 'tenants'] as const,
    queryFn: () => http.get<TenantEntry[]>('/platform/console/tenants'),
    staleTime: 60_000,
  });

export function useTenantCatalogue(enabled = true) {
  return useQuery({ ...tenantCatalogueOptions(), enabled, retry: false });
}

/** Tenant picker over the console catalogue (name and slug searchable). */
export function TenantSelect(props: Omit<SelectProps<UUID | UUID[]>, 'options'>) {
  const q = useTenantCatalogue();
  return (
    <Select<UUID | UUID[]>
      showSearch
      allowClear
      loading={q.isLoading}
      optionFilterProp="label"
      options={(q.data ?? []).map((t) => ({ value: t.id, label: `${t.name} (${t.slug})` }))}
      {...props}
    />
  );
}

/** Tenant name from the catalogue, else the short id. */
export function useTenantName() {
  const q = useTenantCatalogue();
  return (id: UUID | null | undefined) => {
    if (!id) return '—';
    const t = q.data?.find((x) => x.id === id);
    return t ? t.name : id.slice(0, 8);
  };
}
