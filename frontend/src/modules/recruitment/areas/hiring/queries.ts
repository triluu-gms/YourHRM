import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  hiringApi,
  type CostCommand,
  type HireCommand,
  type PeopleStatus,
  type ProgramCommand,
  type QualityDimension,
  type ReportCode,
  type SubmitReferral,
} from './api';

/** Everything of this area hangs under `['rec', 'hiring']` so one invalidation refreshes every view. */
export const hiringKeys = {
  all: ['rec', 'hiring'] as const,
  checklist: (applicationId: UUID) => ['rec', 'hiring', 'checklist', applicationId] as const,
  handoffs: (status: PeopleStatus[]) => ['rec', 'hiring', 'handoffs', status] as const,
  programs: ['rec', 'hiring', 'programs'] as const,
  activePrograms: ['rec', 'hiring', 'programs', 'active'] as const,
  myReferrals: ['rec', 'hiring', 'referrals', 'mine'] as const,
  referrals: (status?: string) => ['rec', 'hiring', 'referrals', status ?? ''] as const,
  costs: (p: { from?: ISODate; to?: ISODate; category?: string }) => ['rec', 'hiring', 'costs', p] as const,
  report: (code: ReportCode, from: ISODate, to: ISODate, dimension?: QualityDimension) =>
    ['rec', 'hiring', 'report', code, from, to, dimension ?? null] as const,
  holds: ['rec', 'hiring', 'holds'] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: hiringKeys.all });
}

export const useChecklist = (applicationId: UUID) =>
  useQuery({ queryKey: hiringKeys.checklist(applicationId), queryFn: () => hiringApi.checklist(applicationId), retry: false });

export function useChecklistActions(applicationId: UUID) {
  const invalidate = useInvalidate();
  return {
    open: useMutation({ mutationFn: () => hiringApi.openChecklist(applicationId), onSuccess: invalidate }),
    portalLink: useMutation({ mutationFn: () => hiringApi.portalLink(applicationId) }),
    verify: useMutation({ mutationFn: (itemId: UUID) => hiringApi.verifyItem(itemId), onSuccess: invalidate }),
    reject: useMutation({
      mutationFn: (p: { itemId: UUID; reason: string }) => hiringApi.rejectItem(p.itemId, p.reason),
      onSuccess: invalidate,
    }),
    waive: useMutation({
      mutationFn: (p: { itemId: UUID; reason: string }) => hiringApi.waiveItem(p.itemId, p.reason),
      onSuccess: invalidate,
    }),
    hire: useMutation({ mutationFn: (body: HireCommand) => hiringApi.hire(applicationId, body), onSuccess: invalidate }),
  };
}

export const useHandoffs = (status: PeopleStatus[]) =>
  useQuery({ queryKey: hiringKeys.handoffs(status), queryFn: () => hiringApi.handoffs(status) });

export function useHandoffActions() {
  const invalidate = useInvalidate();
  return {
    resend: useMutation({ mutationFn: (hireId: UUID) => hiringApi.resend(hireId), onSuccess: invalidate }),
    withdraw: useMutation({
      mutationFn: (p: { hireId: UUID; reasonCode: string }) => hiringApi.withdraw(p.hireId, p.reasonCode),
      onSuccess: invalidate,
    }),
  };
}

export const usePrograms = () => useQuery({ queryKey: hiringKeys.programs, queryFn: hiringApi.programs });
export const useActivePrograms = () => useQuery({ queryKey: hiringKeys.activePrograms, queryFn: hiringApi.activePrograms });

export function useSaveProgram() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: (p: { code: string; body: ProgramCommand }) => hiringApi.saveProgram(p.code, p.body),
    onSuccess: invalidate,
  });
}

export const useMyReferrals = () => useQuery({ queryKey: hiringKeys.myReferrals, queryFn: hiringApi.myReferrals });

export function useSubmitReferral() {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: SubmitReferral) => hiringApi.submitReferral(body), onSuccess: invalidate });
}

export const useReferrals = (status?: string) =>
  useQuery({ queryKey: hiringKeys.referrals(status), queryFn: () => hiringApi.referrals(status) });

export function useReferralActions() {
  const invalidate = useInvalidate();
  return {
    accept: useMutation({ mutationFn: (id: UUID) => hiringApi.acceptReferral(id), onSuccess: invalidate }),
    reject: useMutation({
      mutationFn: (p: { id: UUID; reason: string }) => hiringApi.rejectReferral(p.id, p.reason),
      onSuccess: invalidate,
    }),
  };
}

export const useCosts = (p: { from?: ISODate; to?: ISODate; category?: string }) =>
  useQuery({ queryKey: hiringKeys.costs(p), queryFn: () => hiringApi.costs(p) });

export function useCostActions() {
  const invalidate = useInvalidate();
  return {
    create: useMutation({ mutationFn: (body: CostCommand) => hiringApi.createCost(body), onSuccess: invalidate }),
    void: useMutation({
      mutationFn: (p: { id: UUID; reason: string }) => hiringApi.voidCost(p.id, p.reason),
      onSuccess: invalidate,
    }),
  };
}

export const useReport = (code: ReportCode, from: ISODate, to: ISODate, dimension?: QualityDimension) =>
  useQuery({
    queryKey: hiringKeys.report(code, from, to, dimension),
    queryFn: () => hiringApi.report(code, from, to, dimension),
    retry: false,
  });

export const useHolds = () => useQuery({ queryKey: hiringKeys.holds, queryFn: () => hiringApi.holds(true) });

export function usePrivacyActions() {
  const invalidate = useInvalidate();
  return {
    place: useMutation({
      mutationFn: (p: { candidateId: UUID; reason: string; reviewOn?: ISODate | null }) =>
        hiringApi.placeHold(p.candidateId, p.reason, p.reviewOn),
      onSuccess: invalidate,
    }),
    release: useMutation({
      mutationFn: (p: { holdId: UUID; reason: string }) => hiringApi.releaseHold(p.holdId, p.reason),
      onSuccess: invalidate,
    }),
    retention: useMutation({ mutationFn: (dryRun: boolean) => hiringApi.retention(dryRun), onSuccess: invalidate }),
    leftovers: useMutation({ mutationFn: (candidateId: UUID) => hiringApi.leftovers(candidateId) }),
    anonymise: useMutation({ mutationFn: (candidateId: UUID) => hiringApi.anonymise(candidateId), onSuccess: invalidate }),
  };
}
