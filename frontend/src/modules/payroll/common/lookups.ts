import { useQuery } from '@tanstack/react-query';
import { http, type UUID } from '@/shared/api';

/**
 * Read-only Core / People lookups used by Payroll screens. Payroll may not import other modules (eslint boundaries), so
 * the minimal shape of each endpoint is restated here.
 */
export interface LegalEntityLookup {
  id: UUID;
  code: string;
  current?: { legalNameVi?: string | null; legalNameEn?: string | null; shortName?: string | null } | null;
}

export interface LocationLookup {
  id: UUID;
  code: string;
  legalEntityId?: UUID | null;
  current?: { name?: string | null } | null;
}

/** Core `EmployeeCategoryService.EmployeeCategoryView`. */
export interface EmployeeCategoryLookup {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  active: boolean;
}

/** Core `UserService.UserView` (GET /core/users, a page). */
export interface UserLookup {
  id: UUID;
  login: string;
  displayName?: string | null;
  email?: string | null;
  status: string;
}

/** People `EmployeeDirectoryService.EmployeeRow` (GET /people/employees). */
export interface EmployeeLookup {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  legalEntityId?: UUID | null;
  status: string;
}

interface PageOf<T> {
  items: T[];
  total?: number;
}

export const lookupApi = {
  legalEntities: () => http.get<LegalEntityLookup[]>('/core/legal-entities'),
  locations: () => http.get<LocationLookup[]>('/core/locations'),
  employeeCategories: () => http.get<EmployeeCategoryLookup[]>('/core/employee-categories'),
  users: (q?: string) => http.get<PageOf<UserLookup>>('/core/users', { params: { q, size: 20 } }),
  user: (id: UUID) => http.get<UserLookup>(`/core/users/${id}`),
  employees: (params: { q?: string; legalEntityId?: UUID; size?: number }) =>
    http.get<PageOf<EmployeeLookup>>('/people/employees', { params: { ...params } }),
};

const LONG = 10 * 60_000;
const key = (...parts: unknown[]) => ['pay', 'lookup', ...parts] as const;

export const useLegalEntities = () =>
  useQuery({ queryKey: key('legal-entities'), queryFn: lookupApi.legalEntities, staleTime: LONG });
export const useLocations = () => useQuery({ queryKey: key('locations'), queryFn: lookupApi.locations, staleTime: LONG });
export const useEmployeeCategories = () =>
  useQuery({ queryKey: key('employee-categories'), queryFn: lookupApi.employeeCategories, staleTime: LONG });

export function legalEntityLabel(le: LegalEntityLookup | undefined, language: string): string {
  if (!le) return '';
  const c = le.current;
  const name =
    c?.shortName ||
    (language.startsWith('en') ? c?.legalNameEn || c?.legalNameVi : c?.legalNameVi || c?.legalNameEn);
  return name ? `${le.code} – ${name}` : le.code;
}

/** Payroll's own formula list (`FormulaService.FormulaView`), for pickers outside the formulas area. */
export interface FormulaLookup {
  id: UUID;
  code: string;
  name: string;
  resultType: string;
  status: string;
}

export const usePayFormulas = () =>
  useQuery({
    queryKey: ['pay', 'formulas', 'lookup'] as const,
    queryFn: () => http.get<FormulaLookup[]>('/payroll/formulas'),
    staleTime: 60_000,
  });
