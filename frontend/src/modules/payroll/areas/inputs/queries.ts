import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { inputsApi, type InputChange, type RowInput } from './api';

/** Variable inputs hang under `['pay', 'inputs']` (runs read them too: `inputsChanged`). */
export const inputKeys = {
  all: ['pay', 'inputs'] as const,
  list: (periodId: UUID, params: unknown) => ['pay', 'inputs', 'list', periodId, params] as const,
  batches: (periodId: UUID) => ['pay', 'inputs', 'batches', periodId] as const,
};

export const useInputs = (periodId: UUID | undefined, params: { employmentId?: UUID; status?: string }) =>
  useQuery({
    queryKey: inputKeys.list(periodId ?? '', params),
    queryFn: () => inputsApi.list(periodId as UUID, params),
    enabled: !!periodId,
  });

export const useBatches = (periodId: UUID | undefined) =>
  useQuery({ queryKey: inputKeys.batches(periodId ?? ''), queryFn: () => inputsApi.batches(periodId as UUID), enabled: !!periodId });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: inputKeys.all });
      void qc.invalidateQueries({ queryKey: ['pay', 'runs'] });
    },
  });
}

export const useEnterInputs = (periodId: UUID) => useInvalidating((rows: RowInput[]) => inputsApi.enter(periodId, rows));
export const useChangeInput = () => useInvalidating(({ id, body }: { id: UUID; body: InputChange }) => inputsApi.change(id, body));
export const useCancelInput = () => useInvalidating(({ id, version }: { id: UUID; version: number }) => inputsApi.cancel(id, version));
export const useRollBack = () => useInvalidating(({ id, version }: { id: UUID; version: number }) => inputsApi.rollBack(id, version));
