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

export const internalBoardApi = {
  jobs: (q?: string) => http.get<InternalJobSummary[]>(`${BASE}/jobs`, { params: { q: q || undefined } }),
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
  jobs: (q: string) => ['rec', 'hiring', 'internal-board', 'jobs', q] as const,
  job: (id: UUID) => ['rec', 'hiring', 'internal-board', 'job', id] as const,
};

export const useInternalJobs = (q: string) => useQuery({ queryKey: keys.jobs(q), queryFn: () => internalBoardApi.jobs(q) });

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
