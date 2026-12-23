import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { paymentMethodsApi, type PaymentMethodBody } from './api';

export const methodKeys = {
  all: ['pay', 'payment-methods'] as const,
  list: (f: unknown) => ['pay', 'payment-methods', f] as const,
};

export const usePaymentMethods = (f: { legalEntityId?: UUID; employmentId?: UUID }) =>
  useQuery({ queryKey: methodKeys.list(f), queryFn: () => paymentMethodsApi.list(f), enabled: !!(f.legalEntityId || f.employmentId) });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: methodKeys.all }) });
}

export const useCreatePaymentMethod = () => useInvalidating((b: PaymentMethodBody) => paymentMethodsApi.create(b));
export const useEndPaymentMethod = () =>
  useInvalidating((a: { id: UUID; validTo: ISODate | null; version: number }) => paymentMethodsApi.end(a.id, a.validTo, a.version));
