import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { pitKeys } from '../pit/queries';
import { statutory2Api as api } from './api';

/** Dev3 pay-p2 statutory data hangs under `['pay', 'statutory2']`. */
export const s2Keys = {
  all: ['pay', 'statutory2'] as const,
  siRetro: (le: UUID, month: ISODate, status?: string) => ['pay', 'statutory2', 'si-retro', le, month, status ?? ''] as const,
  siRetroSummary: (le: UUID, month: ISODate) => ['pay', 'statutory2', 'si-retro-summary', le, month] as const,
  siDebt: (le: UUID, from: ISODate, to: ISODate) => ['pay', 'statutory2', 'si-debt', le, from, to] as const,
  siPayments: (le: UUID, from: ISODate, to: ISODate) => ['pay', 'statutory2', 'si-payments', le, from, to] as const,
  siEmployeeDebts: (le: UUID) => ['pay', 'statutory2', 'si-employee-debts', le] as const,
  priorIncome: (le: UUID, year: number) => ['pay', 'statutory2', 'prior-income', le, year] as const,
  pitRetroSettings: (le: UUID, month: ISODate) => ['pay', 'statutory2', 'pit-retro-settings', le, month] as const,
  pitRetroReport: (le: UUID, from: ISODate, to: ISODate) => ['pay', 'statutory2', 'pit-retro-report', le, from, to] as const,
  signOverview: (le: UUID) => ['pay', 'statutory2', 'sign-overview', le] as const,
  signCertificates: (le: UUID, year: number) => ['pay', 'statutory2', 'sign-certificates', le, year] as const,
  signState: (id: UUID) => ['pay', 'statutory2', 'sign-state', id] as const,
};

/** A mutation that refreshes this area's data (and the PIT certificates, whose signature status may change). */
export function useS2Mutation<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: s2Keys.all });
      void qc.invalidateQueries({ queryKey: pitKeys.all });
    },
  });
}

export const useSiRetro = (le: UUID | undefined, month: ISODate, status?: string) =>
  useQuery({ queryKey: s2Keys.siRetro(le ?? '', month, status), queryFn: () => api.siRetroList(le as UUID, month, status), enabled: !!le });
export const useSiRetroSummary = (le: UUID | undefined, month: ISODate) =>
  useQuery({ queryKey: s2Keys.siRetroSummary(le ?? '', month), queryFn: () => api.siRetroSummary(le as UUID, month), enabled: !!le });

export const useSiDebtReport = (le: UUID | undefined, from: ISODate, to: ISODate) =>
  useQuery({ queryKey: s2Keys.siDebt(le ?? '', from, to), queryFn: () => api.siDebtReport(le as UUID, from, to), enabled: !!le });
export const useSiPayments = (le: UUID | undefined, from: ISODate, to: ISODate) =>
  useQuery({ queryKey: s2Keys.siPayments(le ?? '', from, to), queryFn: () => api.siPayments(le as UUID, from, to), enabled: !!le });
export const useSiEmployeeDebts = (le: UUID | undefined) =>
  useQuery({ queryKey: s2Keys.siEmployeeDebts(le ?? ''), queryFn: () => api.siEmployeeDebts(le as UUID), enabled: !!le });

export const usePriorIncomes = (le: UUID | undefined, year: number) =>
  useQuery({ queryKey: s2Keys.priorIncome(le ?? '', year), queryFn: () => api.priorIncomes(le as UUID, year), enabled: !!le });

export const usePitRetroSettings = (le: UUID | undefined, month: ISODate, enabled = true) =>
  useQuery({ queryKey: s2Keys.pitRetroSettings(le ?? '', month), queryFn: () => api.pitRetroSettings(le as UUID, month), enabled: enabled && !!le });
export const usePitRetroReport = (le: UUID | undefined, from: ISODate, to: ISODate) =>
  useQuery({ queryKey: s2Keys.pitRetroReport(le ?? '', from, to), queryFn: () => api.pitRetroReport(le as UUID, from, to), enabled: !!le });

export const useSignOverview = (le: UUID | undefined) =>
  useQuery({ queryKey: s2Keys.signOverview(le ?? ''), queryFn: () => api.signOverview(le as UUID), enabled: !!le });
export const useSignCertificates = (le: UUID | undefined, year: number) =>
  useQuery({ queryKey: s2Keys.signCertificates(le ?? '', year), queryFn: () => api.signCertificates(le as UUID, year), enabled: !!le });
export const useSignState = (id: UUID | null) =>
  useQuery({ queryKey: s2Keys.signState(id ?? ''), queryFn: () => api.signState(id as UUID), enabled: !!id });
