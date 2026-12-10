import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  importsApi,
  RUNNING_STATUSES,
  type ImportJob,
  type JobListParams,
  type RowStatus,
  type UploadRequest,
} from './api';

export const importKeys = {
  all: ['core', 'imports'] as const,
  types: ['core', 'imports', 'types'] as const,
  jobs: (params: JobListParams) => ['core', 'imports', 'jobs', params] as const,
  job: (id: UUID) => ['core', 'imports', 'job', id] as const,
  rows: (id: UUID, status: RowStatus | undefined, page: number, size: number) =>
    ['core', 'imports', 'job', id, 'rows', status ?? 'ALL', page, size] as const,
};

/** Poll interval while a worker parses, validates or commits a job. */
export const POLL_MS = 2000;

const running = (job?: ImportJob) => !!job && RUNNING_STATUSES.includes(job.status);

export function useImportTypes() {
  return useQuery({ queryKey: importKeys.types, queryFn: importsApi.types, staleTime: 5 * 60_000 });
}

export function useImportJobs(params: JobListParams) {
  return useQuery({
    queryKey: importKeys.jobs(params),
    queryFn: () => importsApi.jobs(params),
    // keep the list's progress live while one of its jobs is running
    refetchInterval: (q) => ((q.state.data ?? []).some(running) ? POLL_MS : false),
  });
}

export function useImportJob(id: UUID) {
  return useQuery({
    queryKey: importKeys.job(id),
    queryFn: () => importsApi.job(id),
    refetchInterval: (q) => (running(q.state.data) ? POLL_MS : false),
  });
}

export function useImportRows(id: UUID, status: RowStatus | undefined, page: number, size: number, job?: ImportJob) {
  return useQuery({
    // the job's status is part of the key: rows change when it is validated or committed
    queryKey: [...importKeys.rows(id, status, page, size), job?.status, job?.processedCount],
    queryFn: () => importsApi.rows(id, { status, page, size }),
    enabled: !!job && !['UPLOADED', 'PARSING'].includes(job.status),
    placeholderData: (previous) => previous,
  });
}

/** Every job mutation returns the new job: store it and refresh the lists. */
function useJobMutation<A>(fn: (a: A) => Promise<ImportJob>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (job) => {
      qc.setQueryData(importKeys.job(job.id), job);
      void qc.invalidateQueries({ queryKey: importKeys.all });
    },
    onError: () => void qc.invalidateQueries({ queryKey: importKeys.all }),
  });
}

export const useUploadImport = () => useJobMutation((r: UploadRequest) => importsApi.upload(r));
export const useCommitImport = () => useJobMutation((id: UUID) => importsApi.commit(id));
export const useCancelImport = () => useJobMutation((id: UUID) => importsApi.cancel(id));
export const useRollbackImport = () => useJobMutation((id: UUID) => importsApi.rollback(id));
export const useSignOffImport = () => useJobMutation((id: UUID) => importsApi.signOff(id));
export const useWaiveDifference = () =>
  useJobMutation(({ id, reconciliationId, reason }: { id: UUID; reconciliationId: UUID; reason: string }) =>
    importsApi.waive(id, reconciliationId, reason),
  );
