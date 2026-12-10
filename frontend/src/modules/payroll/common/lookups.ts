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

export interface NamedLookup {
  id: UUID;
  code: string;
  name?: string | null;
  nameVi?: string | null;
  nameEn?: string | null;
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
  orgUnits: () => http.get<NamedLookup[]>('/core/org-units', { params: { includeClosed: true } }),
  costCentres: () => http.get<NamedLookup[]>('/core/cost-centres'),
  user: (id: UUID) => http.get<UserLookup>(`/core/users/${id}`),
  employees: (params: { q?: string; legalEntityId?: UUID; size?: number }) =>
    http.get<PageOf<EmployeeLookup>>('/people/employees', { params: { ...params } }),
};

const LONG = 10 * 60_000;
const key = (...parts: unknown[]) => ['pay', 'lookup', ...parts] as const;

export const useLegalEntities = () =>
  useQuery({ queryKey: key('legal-entities'), queryFn: lookupApi.legalEntities, staleTime: LONG });
export const useLocations = () => useQuery({ queryKey: key('locations'), queryFn: lookupApi.locations, staleTime: LONG });
export const useOrgUnits = () => useQuery({ queryKey: key('org-units'), queryFn: lookupApi.orgUnits, staleTime: LONG });
export const useCostCentres = () => useQuery({ queryKey: key('cost-centres'), queryFn: lookupApi.costCentres, staleTime: LONG });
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

/** Core grade catalogue (`GradeService.GradeView`), flattened over every grade structure. */
export interface GradeLookup {
  id: UUID;
  gradeStructureId: UUID;
  code: string;
  name: string;
  rankOrder: number;
  active: boolean;
}

export const useGrades = () =>
  useQuery({
    queryKey: key('grades'),
    queryFn: async () => {
      const structures = await http.get<{ id: UUID; code: string; name: string }[]>('/core/grade-structures');
      const lists = await Promise.all(structures.map((s) => http.get<GradeLookup[]>(`/core/grade-structures/${s.id}/grades`)));
      return lists.flat().sort((a, b) => a.code.localeCompare(b.code));
    },
    staleTime: LONG,
  });

/** Payroll's own component list (`ComponentView`), for pickers outside the components area. */
export interface PayComponentLookup {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  type: string;
  status: string;
}

export const usePayComponents = () =>
  useQuery({
    queryKey: ['pay', 'components', 'lookup'] as const,
    queryFn: () => http.get<PayComponentLookup[]>('/payroll/components'),
    staleTime: 60_000,
  });

/** Pay groups and the periods of their calendars, for period pickers outside the pay-groups area. */
export interface PayGroupLookup {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  legalEntityId: UUID;
  status: string;
}

export interface PayPeriodLookup {
  id: UUID;
  periodMonth: string;
  periodStart: string;
  periodEnd: string;
  payDate: string;
  status: string;
}

export const usePayGroupsLookup = () =>
  useQuery({
    queryKey: ['pay', 'pay-groups', 'lookup'] as const,
    queryFn: () => http.get<PayGroupLookup[]>('/payroll/pay-groups'),
    staleTime: 60_000,
  });

/** The periods of the latest published (else draft) calendar of each year of a pay group, oldest first. */
export const usePayPeriods = (payGroupId: UUID | undefined) =>
  useQuery({
    queryKey: ['pay', 'pay-groups', 'periods', payGroupId ?? ''] as const,
    queryFn: async () => {
      const calendars = await http.get<{ calendarYear: number; status: string; version: number; periods: PayPeriodLookup[] }[]>(
        `/payroll/pay-groups/${payGroupId}/calendars`,
      );
      const byYear = new Map<number, (typeof calendars)[number]>();
      for (const c of calendars) {
        if (c.status === 'SUPERSEDED') continue;
        const cur = byYear.get(c.calendarYear);
        const better = !cur || (c.status === 'PUBLISHED' && cur.status !== 'PUBLISHED') || (c.status === cur.status && c.version > cur.version);
        if (better) byYear.set(c.calendarYear, c);
      }
      return [...byYear.values()].flatMap((c) => c.periods).sort((a, b) => a.periodMonth.localeCompare(b.periodMonth));
    },
    enabled: !!payGroupId,
    staleTime: 60_000,
  });
