import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { retroApi } from './api';

/** Retro data hangs under `['pay', 'retro']`; it also refreshes runs (a case lands in a run). */
export const retroKeys = {
  all: ['pay', 'retro'] as const,
  cases: (p: unknown) => ['pay', 'retro', 'cases', p] as const,
  report: (p: unknown) => ['pay', 'retro', 'report', p] as const,
};

export const useRetroCases = (p: { legalEntityId?: UUID; status?: string }) =>
  useQuery({ queryKey: retroKeys.cases(p), queryFn: () => retroApi.cases(p) });
export const useRetroReport = (p: { legalEntityId?: UUID; fromMonth?: ISODate; toMonth?: ISODate }, enabled: boolean) =>
  useQuery({ queryKey: retroKeys.report(p), queryFn: () => retroApi.report(p), enabled });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: retroKeys.all });
      void qc.invalidateQueries({ queryKey: ['pay', 'runs'] });
    },
  });
}

export const useDetectRetro = () => useInvalidating((le?: UUID) => retroApi.detect(le));
export const useCancelRetro = (id: UUID) => useInvalidating((reason: string) => retroApi.cancel(id, reason));
