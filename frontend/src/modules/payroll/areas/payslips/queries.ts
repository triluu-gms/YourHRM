import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { payslipsApi } from './api';

/** Payslips hang under `['pay', 'payslips']`. */
export const payslipKeys = {
  all: ['pay', 'payslips'] as const,
  list: (runId: UUID) => ['pay', 'payslips', 'run', runId] as const,
  printList: (runId: UUID) => ['pay', 'payslips', 'run', runId, 'print-list'] as const,
  batches: (runId: UUID) => ['pay', 'payslips', 'run', runId, 'batches'] as const,
  one: (id: UUID) => ['pay', 'payslips', 'one', id] as const,
  deliveries: (id: UUID) => ['pay', 'payslips', 'one', id, 'deliveries'] as const,
};

export const usePayslips = (runId: UUID | undefined) =>
  useQuery({ queryKey: payslipKeys.list(runId ?? ''), queryFn: () => payslipsApi.list(runId as UUID), enabled: !!runId });
export const usePayslip = (id: UUID | null) =>
  useQuery({ queryKey: payslipKeys.one(id ?? ''), queryFn: () => payslipsApi.get(id as UUID), enabled: !!id });
export const useDeliveries = (id: UUID | null) =>
  useQuery({ queryKey: payslipKeys.deliveries(id ?? ''), queryFn: () => payslipsApi.deliveries(id as UUID), enabled: !!id });
export const usePrintList = (runId: UUID | undefined, enabled = true) =>
  useQuery({ queryKey: payslipKeys.printList(runId ?? ''), queryFn: () => payslipsApi.printList(runId as UUID), enabled: !!runId && enabled });
export const usePrintBatches = (runId: UUID | undefined, enabled = true) =>
  useQuery({ queryKey: payslipKeys.batches(runId ?? ''), queryFn: () => payslipsApi.batches(runId as UUID), enabled: !!runId && enabled });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: payslipKeys.all }) });
}

export const useIssuePayslips = () => useInvalidating((runId: UUID) => payslipsApi.issue(runId));
export const usePublishDue = () => useInvalidating(() => payslipsApi.publishDue());
export const useResend = () => useInvalidating((id: UUID) => payslipsApi.resend(id));
export const useNeedsPrint = () => useInvalidating((a: { id: UUID; needsPrint: boolean }) => payslipsApi.needsPrint(a.id, a.needsPrint));
export const usePrint = () => useInvalidating((runId: UUID) => payslipsApi.print(runId));
export const usePayslipPdf = () => useMutation({ mutationFn: payslipsApi.pdf });
export const useBatchPdf = () => useMutation({ mutationFn: payslipsApi.batchPdf });
