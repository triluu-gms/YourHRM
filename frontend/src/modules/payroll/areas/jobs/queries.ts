import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { jobsApi } from './api';

/** Everything of this area hangs under `['pay', 'jobs']` so one invalidation refreshes every view. */
export const jobKeys = {
  all: ['pay', 'jobs'] as const,
  reports: (limit: number) => ['pay', 'jobs', 'reports', limit] as const,
  report: (id: UUID) => ['pay', 'jobs', 'report', id] as const,
};

export const useJobReports = (limit: number) =>
  useQuery({ queryKey: jobKeys.reports(limit), queryFn: () => jobsApi.reports(limit) });
export const useJobReport = (id: UUID) =>
  useQuery({ queryKey: jobKeys.report(id), queryFn: () => jobsApi.report(id) });

export function useRunNightly() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: jobsApi.runNightly,
    onSuccess: () => void qc.invalidateQueries({ queryKey: jobKeys.all }),
  });
}
