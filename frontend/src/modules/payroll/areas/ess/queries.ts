import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { essApi } from './api';

/** The employee's own payroll data hangs under `['pay', 'me']`. */
const key = (...parts: unknown[]) => ['pay', 'me', ...parts] as const;
export const essKeys = { all: key() };

const on = (id: UUID | undefined) => !!id;

/** Payslips stay in memory only while shown (`gcTime: 0`) and are never persisted (BR-SAAS-077, SAAS-P2C-12). */
export const useMyPayslips = (employmentId: UUID | undefined) =>
  useQuery({ queryKey: key('payslips', employmentId), queryFn: () => essApi.payslips(employmentId as UUID), enabled: on(employmentId), gcTime: 0 });
export const useMyPayslip = (id: UUID | null) =>
  useQuery({ queryKey: key('payslip', id), queryFn: () => essApi.payslip(id as UUID), enabled: !!id, gcTime: 0 });
export const usePreference = (employmentId: UUID | undefined) =>
  useQuery({ queryKey: key('preference', employmentId), queryFn: () => essApi.preference(employmentId as UUID), enabled: on(employmentId) });
export const useCertificates = (employmentId: UUID | undefined) =>
  useQuery({ queryKey: key('certificates', employmentId), queryFn: () => essApi.certificates(employmentId as UUID), enabled: on(employmentId) });
export const useIncomeSummary = (employmentId: UUID | undefined, taxYear: number) =>
  useQuery({ queryKey: key('income', employmentId, taxYear), queryFn: () => essApi.incomeSummary(employmentId as UUID, taxYear), enabled: on(employmentId) });
export const useDependantDeductions = (employmentId: UUID | undefined, taxYear: number) =>
  useQuery({ queryKey: key('dependants', employmentId, taxYear), queryFn: () => essApi.dependantDeductions(employmentId as UUID, taxYear), enabled: on(employmentId) });
export const useCommitments = (employmentId: UUID | undefined, taxYear: number) =>
  useQuery({ queryKey: key('commitments', employmentId, taxYear), queryFn: () => essApi.commitments(employmentId as UUID, taxYear), enabled: on(employmentId) });
export const useFinalisation = (employmentId: UUID | undefined, taxYear: number) =>
  useQuery({ queryKey: key('finalisation', employmentId, taxYear), queryFn: () => essApi.finalisation(employmentId as UUID, taxYear), enabled: on(employmentId), retry: false });
export const useMyLoans = (employmentId: UUID | undefined) =>
  useQuery({ queryKey: key('loans', employmentId), queryFn: () => essApi.loans(employmentId as UUID), enabled: on(employmentId) });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: essKeys.all }) });
}

export const usePayslipPdf = () => useMutation({ mutationFn: essApi.payslipPdf });
export const useCertificatePdf = () => useMutation({ mutationFn: essApi.certificatePdf });
export const useSetChannel = () => useInvalidating((a: { employmentId: UUID; channel: string }) => essApi.setChannel(a.employmentId, a.channel));
export const useSetPassword = () => useInvalidating((a: { employmentId: UUID; password: string }) => essApi.setPassword(a.employmentId, a.password));
export const useResetPassword = () => useInvalidating((employmentId: UUID) => essApi.resetPassword(employmentId));
export const useSubmitCommitment = () => useInvalidating(essApi.submitCommitment);
export const useDecideFinalisation = () => useInvalidating(essApi.decideFinalisation);
export const useWithdrawFinalisation = () => useInvalidating((a: { employmentId: UUID; taxYear: number }) => essApi.withdrawFinalisation(a.employmentId, a.taxYear));
