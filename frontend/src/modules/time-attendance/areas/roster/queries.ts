import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  daySwapApi,
  rosterApi,
  shiftSwapApi,
  type DaySwapRequest,
  type LinesRequest,
  type RosterCreateRequest,
  type RosterListParams,
  type ShiftSwapRequest,
  type ShiftSwapStatus,
} from './api';

/** Everything of this area hangs under `['att', 'roster']`. */
export const rosterKeys = {
  all: ['att', 'roster'] as const,
  list: (p: RosterListParams) => ['att', 'roster', 'list', p] as const,
  detail: (id: UUID) => ['att', 'roster', 'detail', id] as const,
  swaps: (p: object) => ['att', 'roster', 'swaps', p] as const,
  mySwaps: () => ['att', 'roster', 'my-swaps'] as const,
  candidates: (date: ISODate) => ['att', 'roster', 'candidates', date] as const,
  daySwaps: (p: object) => ['att', 'roster', 'day-swaps', p] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: rosterKeys.all });
}

export const useRosters = (p: RosterListParams) => useQuery({ queryKey: rosterKeys.list(p), queryFn: () => rosterApi.list(p) });
export const useRoster = (id: UUID | undefined) =>
  useQuery({ queryKey: rosterKeys.detail(id ?? ''), queryFn: () => rosterApi.get(id!), enabled: !!id });

export function useCreateRoster() {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: RosterCreateRequest) => rosterApi.create(body), onSuccess: invalidate });
}

export function useRosterAction() {
  const invalidate = useInvalidate();
  return {
    fill: useMutation({ mutationFn: ({ id, version }: { id: UUID; version: number }) => rosterApi.fill(id, { version }), onSuccess: invalidate }),
    lines: useMutation({ mutationFn: ({ id, body }: { id: UUID; body: LinesRequest }) => rosterApi.putLines(id, body), onSuccess: invalidate }),
    validate: useMutation({ mutationFn: (id: UUID) => rosterApi.validate(id), onSuccess: invalidate }),
    publish: useMutation({
      mutationFn: ({ id, version, overrideReason }: { id: UUID; version: number; overrideReason?: string }) =>
        rosterApi.publish(id, { version, overrideReason }),
      onSuccess: invalidate,
    }),
    copy: useMutation({
      mutationFn: ({ id, periodStart, name }: { id: UUID; periodStart: ISODate; name?: string }) => rosterApi.copy(id, { periodStart, name }),
      onSuccess: invalidate,
    }),
    cancel: useMutation({
      mutationFn: ({ id, version, reason }: { id: UUID; version: number; reason: string }) => rosterApi.cancel(id, { version, reason }),
      onSuccess: invalidate,
    }),
  };
}

export const useShiftSwaps = (p: { orgUnitId?: UUID; status?: ShiftSwapStatus; from: ISODate; to: ISODate }) =>
  useQuery({ queryKey: rosterKeys.swaps(p), queryFn: () => shiftSwapApi.list(p) });
export const useMyShiftSwaps = () => useQuery({ queryKey: rosterKeys.mySwaps(), queryFn: shiftSwapApi.mine });
export const useSwapCandidates = (date: ISODate | undefined) =>
  useQuery({ queryKey: rosterKeys.candidates(date ?? ''), queryFn: () => shiftSwapApi.candidates(date!), enabled: !!date, retry: false });

export function useShiftSwapActions() {
  const invalidate = useInvalidate();
  return {
    request: useMutation({ mutationFn: (body: ShiftSwapRequest) => shiftSwapApi.request(body), onSuccess: invalidate }),
    accept: useMutation({ mutationFn: ({ id, note }: { id: UUID; note?: string }) => shiftSwapApi.accept(id, note), onSuccess: invalidate }),
    decline: useMutation({ mutationFn: ({ id, note }: { id: UUID; note?: string }) => shiftSwapApi.decline(id, note), onSuccess: invalidate }),
    cancel: useMutation({ mutationFn: (id: UUID) => shiftSwapApi.cancel(id), onSuccess: invalidate }),
  };
}

export const useDaySwaps = (p: { legalEntityId?: UUID; from: ISODate; to: ISODate; includeCancelled: boolean }) =>
  useQuery({
    queryKey: rosterKeys.daySwaps(p),
    queryFn: () => daySwapApi.list({ ...p, legalEntityId: p.legalEntityId! }),
    enabled: !!p.legalEntityId,
  });

export function useDaySwapActions() {
  const invalidate = useInvalidate();
  return {
    create: useMutation({ mutationFn: (body: DaySwapRequest) => daySwapApi.create(body), onSuccess: invalidate }),
    cancel: useMutation({
      mutationFn: ({ id, reason, version }: { id: UUID; reason: string; version: number }) => daySwapApi.cancel(id, { reason, version }),
      onSuccess: invalidate,
    }),
  };
}
