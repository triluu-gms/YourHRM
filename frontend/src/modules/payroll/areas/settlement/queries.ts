import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { settlementApi } from './api';

/** Settlements hang under `['pay', 'settlements']`; they also refresh runs (a settlement follows its run). */
export const settlementKeys = {
  all: ['pay', 'settlements'] as const,
  list: (p: unknown) => ['pay', 'settlements', 'list', p] as const,
  one: (id: UUID) => ['pay', 'settlements', 'one', id] as const,
};

export const useSettlements = (p: { legalEntityId?: UUID; status?: string }) =>
  useQuery({ queryKey: settlementKeys.list(p), queryFn: () => settlementApi.list(p) });
export const useSettlement = (id: UUID) => useQuery({ queryKey: settlementKeys.one(id), queryFn: () => settlementApi.get(id) });

export function useSettlementMutation<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: settlementKeys.all });
      void qc.invalidateQueries({ queryKey: ['pay', 'runs'] });
    },
  });
}
