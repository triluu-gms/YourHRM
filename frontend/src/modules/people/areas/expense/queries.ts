import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { saveBlob, type ISODate, type UUID } from '@/shared/api';
import { expenseApi, type AdvanceInput, type BatchView, type ClaimInput } from './api';

export const expenseKeys = {
  all: ['people', 'expense'] as const,
  advances: (status?: string, overdue?: boolean) => ['people', 'expense', 'advances', { status, overdue }] as const,
  claims: (status?: string) => ['people', 'expense', 'claims', { status }] as const,
  pending: ['people', 'expense', 'exports', 'pending'] as const,
  batches: ['people', 'expense', 'exports', 'batches'] as const,
  myAdvances: ['people', 'expense', 'me', 'advances'] as const,
  myClaims: ['people', 'expense', 'me', 'claims'] as const,
};

export const useAdvances = (status?: string, overdue?: boolean) =>
  useQuery({ queryKey: expenseKeys.advances(status, overdue), queryFn: () => expenseApi.advances(status, overdue) });
export const useClaims = (status?: string) => useQuery({ queryKey: expenseKeys.claims(status), queryFn: () => expenseApi.claims(status) });
export const usePendingExport = () => useQuery({ queryKey: expenseKeys.pending, queryFn: expenseApi.pending });
export const useBatches = () => useQuery({ queryKey: expenseKeys.batches, queryFn: expenseApi.batches });
export const useMyAdvances = () => useQuery({ queryKey: expenseKeys.myAdvances, queryFn: expenseApi.myAdvances });
export const useMyClaims = () => useQuery({ queryKey: expenseKeys.myClaims, queryFn: expenseApi.myClaims });

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: expenseKeys.all });
}

export function usePayAdvance() {
  const done = useInvalidate();
  return useMutation({
    mutationFn: (v: { id: UUID; paidDate: ISODate; reference?: string; version: number }) =>
      expenseApi.pay(v.id, v.paidDate, v.reference, v.version),
    onSuccess: done,
  });
}

export function useRequestOverdueDeductions() {
  const done = useInvalidate();
  return useMutation({ mutationFn: expenseApi.requestOverdueDeductions, onSuccess: done });
}

export function useExportBatch() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (legalEntityId?: UUID | null) => expenseApi.export(legalEntityId), onSuccess: done });
}

export function useDownloadBatch() {
  return useMutation({
    mutationFn: async (b: BatchView) => {
      const { blob, fileName } = await expenseApi.batchFile(b.id);
      saveBlob(blob, fileName ?? `${b.batchNo}.csv`);
    },
  });
}

export function useCreateMyAdvance() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (body: AdvanceInput) => expenseApi.createMyAdvance(body), onSuccess: done });
}

export function useSubmitMyAdvance() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; version: number }) => expenseApi.submitMyAdvance(v.id, v.version), onSuccess: done });
}

export const useMyTypes = () => useQuery({ queryKey: [...expenseKeys.all, 'me', 'types'], queryFn: expenseApi.myTypes });
export const useMyTrips = () => useQuery({ queryKey: [...expenseKeys.all, 'me', 'trips'], queryFn: expenseApi.myTrips });

export function useCreateMyClaim() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (body: ClaimInput) => expenseApi.createMyClaim(body), onSuccess: done });
}

export function useSubmitMyClaim() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; version: number }) => expenseApi.submitMyClaim(v.id, v.version), onSuccess: done });
}
