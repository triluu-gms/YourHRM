import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { useMe } from '@/shared/auth';

/**
 * Internal job board for employees in ESS (BR-REC-015): `CareerSiteController` `/recruitment/internal-board/*`.
 * Kept apart from `./api.ts` so the board page owns its own file (rec p2 round 4, Dev2).
 */
const BASE = '/recruitment/internal-board';

/** `CareerSiteService.JobSummary`. */
export interface InternalJobSummary {
  id: UUID;
  code: string;
  titleVi: string;
  titleEn?: string | null;
  orgUnitId?: UUID | null;
  orgUnitName?: string | null;
  locationId?: UUID | null;
  locationName?: string | null;
  jobLevelCode?: string | null;
  employmentType?: string | null;
  salaryText?: string | null;
  vacancies: number;
  postedAt?: ISOInstant | null;
  validThrough?: ISOInstant | null;
}

/** `CareerSiteService.PublicQuestion`: a screening question without its knock-out answer. */
export interface ScreeningQuestion {
  code: string;
  type: 'YES_NO' | 'CHOICE' | 'NUMBER' | 'TEXT' | string;
  textVi: string;
  textEn?: string | null;
  options?: string[] | null;
}

/** `CareerSiteService.JobDetail`. */
export interface InternalJobDetail {
  job: InternalJobSummary;
  jdVi?: string | null;
  jdEn?: string | null;
  requirements?: string | null;
  screeningQuestions?: ScreeningQuestion[] | null;
}

/** `CareerSiteService.InternalApplyForm`. */
export interface InternalApplyForm {
  employmentId: UUID;
  screeningAnswers: { code: string; answer: unknown }[];
}

/** `CareerSiteService.ApplyResult`. */
export interface ApplyResult {
  applicationId: UUID;
  duplicate: boolean;
}

/**
 * The board's search (BR-REC-014): free text plus org unit, location and job level, combined with AND by the API
 * (`OpeningStore.published`). Empty values are left out of the request.
 */
export interface InternalJobFilter {
  q?: string;
  orgUnitId?: UUID;
  locationId?: UUID;
  jobLevel?: string;
}

/** Page size of the option source: the API's maximum (`CareerSiteService.jobs` caps `limit` at 200). */
export const OPTION_SOURCE_LIMIT = 200;

export const internalBoardApi = {
  jobs: (f: InternalJobFilter = {}, limit?: number) =>
    http.get<InternalJobSummary[]>(`${BASE}/jobs`, {
      params: {
        q: f.q || undefined,
        orgUnitId: f.orgUnitId || undefined,
        locationId: f.locationId || undefined,
        jobLevel: f.jobLevel || undefined,
        limit,
      },
    }),
  job: (id: UUID) => http.get<InternalJobDetail>(`${BASE}/jobs/${id}`),
  /** Multipart: part `application` (JSON) and optional part `cv`. 409 `already-applied` when applied before. */
  apply: (id: UUID, form: InternalApplyForm, cv?: File | null) => {
    const body = new FormData();
    body.append('application', new Blob([JSON.stringify(form)], { type: 'application/json' }));
    if (cv) body.append('cv', cv);
    return http.post<ApplyResult>(`${BASE}/jobs/${id}/apply`, body);
  },
};

const keys = {
  jobs: (f: InternalJobFilter) =>
    ['rec', 'hiring', 'internal-board', 'jobs', f.q ?? '', f.orgUnitId ?? '', f.locationId ?? '', f.jobLevel ?? ''] as const,
  options: ['rec', 'hiring', 'internal-board', 'filter-options'] as const,
  job: (id: UUID) => ['rec', 'hiring', 'internal-board', 'job', id] as const,
};

export const useInternalJobs = (f: InternalJobFilter) =>
  useQuery({ queryKey: keys.jobs(f), queryFn: () => internalBoardApi.jobs(f) });

export interface FilterOption {
  value: string;
  label: string;
}

export interface InternalBoardFilterOptions {
  orgUnits: FilterOption[];
  locations: FilterOption[];
  jobLevels: FilterOption[];
}

const byLabel = (a: FilterOption, b: FilterOption) => a.label.localeCompare(b.label, 'vi');

/**
 * Distinct org units, locations and job levels of the openings on the board. An employee holding only
 * `rec.internal_board.self` cannot read Core's org-unit / location lists (`core.org_unit.view`,
 * `core.location.view`), so the options come from the board itself: every value offered matches at least one
 * visible opening.
 */
export function filterOptions(jobs: InternalJobSummary[]): InternalBoardFilterOptions {
  const orgUnits = new Map<string, string>();
  const locations = new Map<string, string>();
  const jobLevels = new Set<string>();
  for (const j of jobs) {
    if (j.orgUnitId) orgUnits.set(j.orgUnitId, j.orgUnitName || orgUnits.get(j.orgUnitId) || j.orgUnitId);
    if (j.locationId) locations.set(j.locationId, j.locationName || locations.get(j.locationId) || j.locationId);
    if (j.jobLevelCode) jobLevels.add(j.jobLevelCode);
  }
  const toOptions = (m: Map<string, string>) => [...m].map(([value, label]) => ({ value, label })).sort(byLabel);
  return {
    orgUnits: toOptions(orgUnits),
    locations: toOptions(locations),
    jobLevels: [...jobLevels].map((v) => ({ value: v, label: v })).sort(byLabel),
  };
}

/** The filter options, read once from the unfiltered board (up to {@link OPTION_SOURCE_LIMIT} openings). */
export function useInternalBoardFilterOptions() {
  return useQuery({
    queryKey: keys.options,
    queryFn: () => internalBoardApi.jobs({}, OPTION_SOURCE_LIMIT),
    select: filterOptions,
    staleTime: 5 * 60_000,
  });
}

export const useInternalJob = (id: UUID | undefined) =>
  useQuery({ queryKey: keys.job(id ?? ''), queryFn: () => internalBoardApi.job(id!), enabled: !!id });

export function useApplyInternal() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { id: UUID; form: InternalApplyForm; cv?: File | null }) => internalBoardApi.apply(v.id, v.form, v.cv),
    onSuccess: () => void qc.invalidateQueries({ queryKey: ['rec', 'hiring'] }),
  });
}

/** People `EssService.MyEmployment` reduced to its employment reference. */
interface MyEmploymentRow {
  employment: { employmentId: UUID; employeeNo?: string; status?: string; hireDate?: ISODate | null };
}

export interface OwnEmployment {
  employmentId: UUID;
  employeeNo?: string;
  status?: string;
}

/**
 * The caller's own employments (the apply endpoint takes an explicit `employmentId` in the SELF scope): People's
 * `/me/employments`, else the employment linked to the user account.
 */
export function useOwnEmployments(): { employments: OwnEmployment[]; ready: boolean } {
  const me = useMe();
  const q = useQuery({
    queryKey: ['rec', 'hiring', 'my-employments'] as const,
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
