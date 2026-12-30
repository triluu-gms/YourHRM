import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  disciplineApi,
  type Hearing,
  type ListFilter,
  type NewLiability,
  type NewSuspension,
  type Proposal,
  type Signatory,
  type SuspensionOutcome,
} from './api';

export const disciplineKeys = {
  all: ['people', 'discipline'] as const,
  cases: ['people', 'discipline', 'cases'] as const,
  case: (id: UUID) => ['people', 'discipline', 'case', id] as const,
  rewards: ['people', 'discipline', 'rewards'] as const,
  suspensions: (employmentId: UUID) => ['people', 'discipline', 'suspensions', employmentId] as const,
  liabilities: (employmentId: UUID) => ['people', 'discipline', 'liabilities', employmentId] as const,
  liability: (id: UUID) => ['people', 'discipline', 'liability', id] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: disciplineKeys.all });
}

export const useCase = (id: UUID) => useQuery({ queryKey: disciplineKeys.case(id), queryFn: () => disciplineApi.case(id) });

export const useSuspensions = (employmentId: UUID | undefined) =>
  useQuery({
    queryKey: disciplineKeys.suspensions(employmentId ?? ''),
    queryFn: () => disciplineApi.suspensionsOf(employmentId!),
    enabled: !!employmentId,
  });

export const useLiabilities = (employmentId: UUID | undefined) =>
  useQuery({
    queryKey: disciplineKeys.liabilities(employmentId ?? ''),
    queryFn: () => disciplineApi.liabilitiesOf(employmentId!),
    enabled: !!employmentId,
  });

/** Tenant-wide lists in the caller's scope (P2C Dev8, gap 1). */
export const useSuspensionList = (f: ListFilter) =>
  useQuery({ queryKey: [...disciplineKeys.all, 'suspension-list', f], queryFn: () => disciplineApi.suspensions(f) });

export const useLiabilityList = (f: ListFilter) =>
  useQuery({ queryKey: [...disciplineKeys.all, 'liability-list', f], queryFn: () => disciplineApi.liabilities(f) });

export const useLiability = (id: UUID) =>
  useQuery({ queryKey: disciplineKeys.liability(id), queryFn: () => disciplineApi.liability(id) });

/** Case steps (BR-PPL-080/081/084): hearing, proposal, cancel, early expungement. */
export function useCaseActions(id: UUID) {
  const done = useInvalidate();
  return {
    hearing: useMutation({ mutationFn: (body: Hearing) => disciplineApi.hearing(id, body), onSuccess: done }),
    propose: useMutation({ mutationFn: (body: Proposal) => disciplineApi.propose(id, body), onSuccess: done }),
    cancel: useMutation({
      mutationFn: (v: { reason: string; version: number }) => disciplineApi.cancelCase(id, v.reason, v.version),
      onSuccess: done,
    }),
    expunge: useMutation({
      mutationFn: (v: { reason: string; version: number }) => disciplineApi.expunge(id, v.reason, v.version),
      onSuccess: done,
    }),
    close: useMutation({
      mutationFn: (v: { reason: string; version: number }) => disciplineApi.closeCase(id, v.reason, v.version),
      onSuccess: done,
    }),
    minutes: useMutation({
      mutationFn: (v: { file: File; version: number }) => disciplineApi.uploadMinutes(id, v.file, v.version),
      onSuccess: done,
    }),
  };
}

/** Work suspensions (BR-PPL-082). */
export function useSuspensionActions() {
  const done = useInvalidate();
  return {
    create: useMutation({ mutationFn: (body: NewSuspension) => disciplineApi.suspend(body), onSuccess: done }),
    end: useMutation({
      mutationFn: (v: { id: UUID; endedOn: ISODate | null; outcome: SuspensionOutcome; version: number }) =>
        disciplineApi.endSuspension(v.id, v.endedOn, v.outcome, v.version),
      onSuccess: done,
    }),
    cancel: useMutation({
      mutationFn: (v: { id: UUID; reason: string; version: number }) => disciplineApi.cancelSuspension(v.id, v.reason, v.version),
      onSuccess: done,
    }),
  };
}

/** Material liability (BR-PPL-083). */
export function useLiabilityActions() {
  const done = useInvalidate();
  return {
    create: useMutation({ mutationFn: (body: NewLiability) => disciplineApi.createLiability(body), onSuccess: done }),
    submit: useMutation({
      mutationFn: (v: { id: UUID } & Signatory) =>
        disciplineApi.submitLiability(v.id, { signatoryName: v.signatoryName, signatoryTitle: v.signatoryTitle, version: v.version }),
      onSuccess: done,
    }),
    cancel: useMutation({
      mutationFn: (v: { id: UUID; reason: string; version: number }) => disciplineApi.cancelLiability(v.id, v.reason, v.version),
      onSuccess: done,
    }),
  };
}
