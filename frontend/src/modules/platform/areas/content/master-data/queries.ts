import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { masterDataApi, type ReleaseDraft, type ReleaseView } from './api';

export const masterDataKeys = {
  all: ['platform', 'master-data'] as const,
  list: (status?: string) => ['platform', 'master-data', 'list', status ?? ''] as const,
  one: (id: UUID) => ['platform', 'master-data', 'one', id] as const,
  validation: (id: UUID) => ['platform', 'master-data', 'validation', id] as const,
  diff: (id: UUID) => ['platform', 'master-data', 'diff', id] as const,
};

export const useReleases = (status?: string) => useQuery({ queryKey: masterDataKeys.list(status), queryFn: () => masterDataApi.list(status) });
export const useRelease = (id: UUID) => useQuery({ queryKey: masterDataKeys.one(id), queryFn: () => masterDataApi.get(id) });
export const useValidation = (id: UUID) => useQuery({ queryKey: masterDataKeys.validation(id), queryFn: () => masterDataApi.validation(id) });
export const useDiff = (id: UUID, enabled: boolean) => useQuery({ queryKey: masterDataKeys.diff(id), queryFn: () => masterDataApi.diff(id), enabled });

/** A release mutation refreshes the release, its validation and diff, and the list. */
function useReleaseMutation<A>(fn: (a: A) => Promise<ReleaseView>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (r) => {
      qc.setQueryData(masterDataKeys.one(r.id), r);
      void qc.invalidateQueries({ queryKey: masterDataKeys.validation(r.id) });
      void qc.invalidateQueries({ queryKey: masterDataKeys.diff(r.id) });
      void qc.invalidateQueries({ queryKey: ['platform', 'master-data', 'list'] });
    },
    // a failed publication is recorded on the release (`lastError`): show it
    onError: () => qc.invalidateQueries({ queryKey: masterDataKeys.all }),
  });
}

export const useCreateRelease = () => useReleaseMutation((d: ReleaseDraft) => masterDataApi.create(d));
export const useUpdateRelease = (id: UUID) => useReleaseMutation((d: ReleaseDraft) => masterDataApi.update(id, d));
export const useUploadRelease = (id: UUID) => useReleaseMutation((f: File) => masterDataApi.upload(id, f));
export const useSubmitRelease = (id: UUID) => useReleaseMutation(() => masterDataApi.submit(id));
export const useApproveRelease = (id: UUID) => useReleaseMutation((note?: string) => masterDataApi.approve(id, note));
export const useSendBackRelease = (id: UUID) => useReleaseMutation((note: string) => masterDataApi.sendBack(id, note));
export const usePublishRelease = (id: UUID) => useReleaseMutation(() => masterDataApi.publish(id));
export const useWithdrawRelease = (id: UUID) => useReleaseMutation(() => masterDataApi.withdraw(id));
