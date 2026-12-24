import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { advancesApi, type AdvanceBody, type AdvanceFilter } from './api';

/** Salary advances hang under `['pay', 'advances']`; they also change loans. */
export const advanceKeys = {
  all: ['pay', 'advances'] as const,
  list: (f: AdvanceFilter) => ['pay', 'advances', 'list', f] as const,
  mine: (employmentId: UUID) => ['pay', 'advances', 'mine', employmentId] as const,
  cap: (self: boolean, employmentId: UUID, month: ISODate) => ['pay', 'advances', 'cap', self, employmentId, month] as const,
};

export const useAdvances = (f: AdvanceFilter) =>
  useQuery({ queryKey: advanceKeys.list(f), queryFn: () => advancesApi.list(f), enabled: !!(f.legalEntityId || f.employmentId) });
export const useMyAdvances = (employmentId: UUID | undefined) =>
  useQuery({ queryKey: advanceKeys.mine(employmentId ?? ''), queryFn: () => advancesApi.mine(employmentId as UUID), enabled: !!employmentId });
export const useAdvanceCap = (self: boolean, employmentId: UUID | undefined, month: ISODate | null) =>
  useQuery({
    queryKey: advanceKeys.cap(self, employmentId ?? '', month ?? ''),
    queryFn: () => (self ? advancesApi.myCap : advancesApi.cap)(employmentId as UUID, month as ISODate),
    enabled: !!employmentId && !!month,
  });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: advanceKeys.all });
      void qc.invalidateQueries({ queryKey: ['pay', 'loans'] });
    },
  });
}

export const useRequestAdvance = (self: boolean) => useInvalidating((b: AdvanceBody) => (self ? advancesApi.requestMine(b) : advancesApi.request(b)));
export const useAdvancePaid = () => useInvalidating((a: { id: UUID; paidAt: ISODate | null; version: number }) => advancesApi.paid(a.id, a.paidAt, a.version));
export const useCancelAdvance = () => useInvalidating((a: { id: UUID; reason: string | null; version: number }) => advancesApi.cancel(a.id, a.reason, a.version));
export const useCancelMyAdvance = () => useInvalidating((a: { id: UUID; version: number }) => advancesApi.cancelMine(a.id, a.version));
