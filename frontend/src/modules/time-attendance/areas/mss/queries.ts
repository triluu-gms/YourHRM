import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { mssApi, type TripInput, type TripKind, type TripStatus } from './api';

/** Everything of this area hangs under `['att', 'mss']`. */
export const mssKeys = {
  all: ['att', 'mss'] as const,
  dashboard: (orgUnitId: UUID | undefined, date: ISODate) => ['att', 'mss', 'dashboard', orgUnitId ?? '', date] as const,
  team: (orgUnitId: UUID | undefined, from: ISODate, to: ISODate) => ['att', 'mss', 'team', orgUnitId ?? '', from, to] as const,
  myTeam: (from: ISODate, to: ISODate) => ['att', 'mss', 'my-team', from, to] as const,
  trips: (p: object) => ['att', 'mss', 'trips', p] as const,
  confirmations: ['att', 'mss', 'confirmations'] as const,
  signoffs: (periodId: UUID) => ['att', 'mss', 'signoffs', periodId] as const,
  periodConfirmations: (periodId: UUID) => ['att', 'mss', 'period-confirmations', periodId] as const, // Dev4 ta-p2-r4
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: mssKeys.all });
}

export const useDashboard = (orgUnitId: UUID | undefined, date: ISODate) =>
  useQuery({ queryKey: mssKeys.dashboard(orgUnitId, date), queryFn: () => mssApi.dashboard({ orgUnitId, date }) });

export const useTeamCalendar = (orgUnitId: UUID | undefined, from: ISODate, to: ISODate) =>
  useQuery({ queryKey: mssKeys.team(orgUnitId, from, to), queryFn: () => mssApi.teamCalendar({ orgUnitId, from, to }) });

export const useMyTeamCalendar = (from: ISODate, to: ISODate) =>
  useQuery({ queryKey: mssKeys.myTeam(from, to), queryFn: () => mssApi.myTeamCalendar({ from, to }) });

export const useTrips = (p: { from: ISODate; to: ISODate; kind?: TripKind; status?: TripStatus }) =>
  useQuery({ queryKey: mssKeys.trips(p), queryFn: () => mssApi.trips(p) });

export const useRequestTrip = (employmentId: UUID) => {
  const done = useInvalidate();
  return useMutation({ mutationFn: (body: TripInput) => mssApi.requestTrip(employmentId, body), onSuccess: done });
};

export const useCancelTrip = () => {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; reason: string }) => mssApi.cancelTrip(v.id, v.reason), onSuccess: done });
};

export const useMyConfirmations = () => useQuery({ queryKey: mssKeys.confirmations, queryFn: () => mssApi.myConfirmations() });

export const useAnswer = () => {
  const done = useInvalidate();
  return useMutation({
    mutationFn: (v: { periodId: UUID; action: 'CONFIRM' | 'DISPUTE'; comment?: string }) =>
      mssApi.answer(v.periodId, { action: v.action, comment: v.comment }),
    onSuccess: done,
  });
};

export const useSignoffs = (periodId: UUID) =>
  useQuery({ queryKey: mssKeys.signoffs(periodId), queryFn: () => mssApi.signoffs(periodId) });

export const useSign = (periodId: UUID) => {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { orgUnitId: UUID; comment?: string }) => mssApi.sign(periodId, v.orgUnitId, v.comment), onSuccess: done });
};

export const useRevoke = () => {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; reason: string }) => mssApi.revoke(v.id, v.reason), onSuccess: done });
};

export const useRunEscalation = () => useMutation({ mutationFn: (legalEntityId?: UUID) => mssApi.runEscalation(legalEntityId) });

// Dev4 ta-p2-r4 (D-ta-r3-dev4-02): HR's list of the answers of a period and closing a comment-only dispute
export const usePeriodConfirmations = (periodId: UUID) =>
  useQuery({ queryKey: mssKeys.periodConfirmations(periodId), queryFn: () => mssApi.confirmations(periodId) });

export const useCloseDispute = () => {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; reason: string }) => mssApi.closeDispute(v.id, v.reason), onSuccess: done });
};
// end Dev4 ta-p2-r4
