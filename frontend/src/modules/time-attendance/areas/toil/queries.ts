import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { toilApi, type ToilAdjustInput } from './api';

export const toilKeys = {
  all: ['att', 'toil'] as const,
  balance: (employmentId: UUID) => ['att', 'toil', 'balance', employmentId] as const,
  ledger: (employmentId: UUID) => ['att', 'toil', 'ledger', employmentId] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: toilKeys.all });
}

export const useToilBalance = (employmentId?: UUID) =>
  useQuery({
    queryKey: toilKeys.balance(employmentId ?? ''),
    queryFn: () => toilApi.balance(employmentId as UUID),
    enabled: !!employmentId,
  });

export const useToilLedger = (employmentId?: UUID) =>
  useQuery({
    queryKey: toilKeys.ledger(employmentId ?? ''),
    queryFn: () => toilApi.ledger(employmentId as UUID),
    enabled: !!employmentId,
  });

export function useToilAdjust(employmentId: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: ToilAdjustInput) => toilApi.adjust(employmentId, body), onSuccess: invalidate });
}

export function useToilSettle(employmentId: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (lwd: ISODate) => toilApi.settle(employmentId, lwd), onSuccess: invalidate });
}

export function useToilExpiry() {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (asOf: ISODate) => toilApi.expire(asOf), onSuccess: invalidate });
}
