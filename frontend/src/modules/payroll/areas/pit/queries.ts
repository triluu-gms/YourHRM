import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiProblem, type ISODate, type UUID } from '@/shared/api';
import { casualApi, pitApi, type Finalisation } from './api';

/** PIT data hangs under `['pay', 'pit']`, casual income under `['pay', 'casual']`. */
export const pitKeys = {
  all: ['pay', 'pit'] as const,
  of: (...parts: unknown[]) => ['pay', 'pit', ...parts] as const,
};
export const casualKeys = {
  all: ['pay', 'casual'] as const,
  of: (...parts: unknown[]) => ['pay', 'casual', ...parts] as const,
};

/** A mutation that refreshes every PIT (and casual) query on success. */
export function usePitMutation<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: pitKeys.all });
      void qc.invalidateQueries({ queryKey: casualKeys.all });
    },
  });
}

// ------------------------------------------------------------------------------------------------ reports

export const useMonthlyReport = (le: UUID | undefined, month: ISODate) =>
  useQuery({ queryKey: pitKeys.of('monthly', le, month), queryFn: () => pitApi.monthly(le as UUID, month), enabled: !!le });
export const useYtd = (employmentId: UUID | undefined, year: number) =>
  useQuery({ queryKey: pitKeys.of('ytd', employmentId, year), queryFn: () => pitApi.ytd(employmentId as UUID, year), enabled: !!employmentId });
export const useTaxCodeCheck = (le: UUID | undefined, month: ISODate, enabled: boolean) =>
  useQuery({ queryKey: pitKeys.of('tax-code', le, month), queryFn: () => pitApi.taxCodeCheck(le as UUID, month), enabled: enabled && !!le });
export const useRecalculation = (p: { personId: UUID; taxYear: number; residency?: string } | null) =>
  useQuery({ queryKey: pitKeys.of('recalc', p), queryFn: () => pitApi.residencyRecalculation(p as NonNullable<typeof p>), enabled: !!p });

// ------------------------------------------------------------------------------------------------ declarations, finalisation

export const usePitDeclarations = (le: UUID | undefined, year: number) =>
  useQuery({ queryKey: pitKeys.of('declarations', le, year), queryFn: () => pitApi.declarations(le as UUID, year), enabled: !!le });
export const usePitDeclaration = (id: UUID | null) =>
  useQuery({ queryKey: pitKeys.of('declaration', id), queryFn: () => pitApi.declaration(id as UUID), enabled: !!id });

/** The latest finalisation of the year, or null when none was calculated yet (the API answers 404). */
export const useFinalisation = (le: UUID | undefined, year: number) =>
  useQuery({
    queryKey: pitKeys.of('finalisation', le, year),
    queryFn: async (): Promise<Finalisation | null> => {
      try {
        return await pitApi.finalisation(le as UUID, year);
      } catch (e) {
        if (e instanceof ApiProblem && e.status === 404) return null;
        throw e;
      }
    },
    enabled: !!le,
  });
export const useQttReturn = (id: UUID | undefined, enabled: boolean) =>
  useQuery({ queryKey: pitKeys.of('return', id), queryFn: () => pitApi.qttReturn(id as UUID), enabled: enabled && !!id });

export const useAuthorisations = (le: UUID | undefined, year: number, status?: string) =>
  useQuery({ queryKey: pitKeys.of('authorisations', le, year, status), queryFn: () => pitApi.authorisations(le as UUID, year, status), enabled: !!le });

// ------------------------------------------------------------------------------------------------ commitments, residency, certificates

export const useCommitments = (p: { taxYear?: number; employmentId?: UUID }) =>
  useQuery({ queryKey: pitKeys.of('commitments', p), queryFn: () => pitApi.commitments(p) });
export const useResidencyChecks = (le: UUID | undefined, year: number) =>
  useQuery({ queryKey: pitKeys.of('residency', le, year), queryFn: () => pitApi.residencyChecks(le as UUID, year), enabled: !!le });
export const useCertificateSeries = (le: UUID | undefined) =>
  useQuery({ queryKey: pitKeys.of('series', le), queryFn: () => pitApi.series(le as UUID), enabled: !!le });
export const useCertificates = (le: UUID | undefined, year: number) =>
  useQuery({ queryKey: pitKeys.of('certificates', le, year), queryFn: () => pitApi.certificates(le as UUID, year), enabled: !!le });

// ------------------------------------------------------------------------------------------------ casual income

export const useCasualPayees = (p: { name?: string; status?: string }) =>
  useQuery({ queryKey: casualKeys.of('payees', p), queryFn: () => casualApi.payees(p) });
export const useCasualPayments = (p: { legalEntityId?: UUID; fromMonth?: ISODate; toMonth?: ISODate }, enabled = true) =>
  useQuery({ queryKey: casualKeys.of('payments', p), queryFn: () => casualApi.payments(p), enabled });
