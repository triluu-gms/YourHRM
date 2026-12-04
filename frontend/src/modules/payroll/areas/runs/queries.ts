import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { runsApi, simulationApi, type CreateRunBody, type PopulationBody, type Run } from './api';

/** Runs hang under `['pay', 'runs']`. */
export const runKeys = {
  all: ['pay', 'runs'] as const,
  list: (p: unknown) => ['pay', 'runs', 'list', p] as const,
  run: (id: UUID) => ['pay', 'runs', 'run', id] as const,
  sub: (id: UUID, what: string, extra?: unknown) => ['pay', 'runs', 'run', id, what, extra ?? ''] as const,
};

const calculating = (r?: Run) => r?.calcPhase === 'SNAPSHOTTING' || r?.calcPhase === 'CALCULATING';

export const useRuns = (params: { payGroupId?: UUID; payPeriodId?: UUID; status?: string; runType?: string }) =>
  useQuery({ queryKey: runKeys.list(params), queryFn: () => runsApi.list(params) });

/** Polls every 2 s while the run is being snapshotted or calculated. */
export const useRun = (id: UUID) =>
  useQuery({
    queryKey: runKeys.run(id),
    queryFn: () => runsApi.get(id),
    refetchInterval: (q) => (calculating(q.state.data) ? 2000 : false),
  });

export const useRunEmployees = (id: UUID, status?: string, enabled = true) =>
  useQuery({ queryKey: runKeys.sub(id, 'employees', status), queryFn: () => runsApi.employees(id, status), enabled });
export const useRunEmployee = (id: UUID, employmentId: UUID | null) =>
  useQuery({
    queryKey: runKeys.sub(id, 'employee', employmentId),
    queryFn: () => runsApi.employee(id, employmentId as UUID),
    enabled: !!employmentId,
  });
export const useExceptions = (id: UUID, enabled = true) =>
  useQuery({ queryKey: runKeys.sub(id, 'exceptions'), queryFn: () => runsApi.exceptions(id), enabled });
export const useChanges = (id: UUID) => useQuery({ queryKey: runKeys.sub(id, 'changes'), queryFn: () => runsApi.changes(id) });
export const useUnlockRequests = (id: UUID) => useQuery({ queryKey: runKeys.sub(id, 'unlocks'), queryFn: () => runsApi.unlockRequests(id) });
export const useAuditObjects = (id: UUID) => useQuery({ queryKey: runKeys.sub(id, 'audit'), queryFn: () => runsApi.audit(id) });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: runKeys.all }) });
}

export const useCreateRun = () => useInvalidating((b: CreateRunBody) => runsApi.create(b));
export const useDeleteRun = () => useInvalidating((id: UUID) => runsApi.remove(id));

/** Every lifecycle action of one run. */
export function useRunActions(id: UUID) {
  return {
    calculate: useInvalidating(() => runsApi.calculate(id)),
    cancel: useInvalidating((reason: string) => runsApi.cancel(id, reason)),
    population: useInvalidating((b: PopulationBody) => runsApi.population(id, b)),
    defer: useInvalidating(() => runsApi.deferInputChanges(id)),
    submit: useInvalidating(() => runsApi.submit(id)),
    withdraw: useInvalidating(() => runsApi.withdraw(id)),
    releaseHold: useInvalidating((reason?: string) => runsApi.releaseHold(id, reason)),
    unlock: useInvalidating((reason: string) => runsApi.requestUnlock(id, reason)),
    paid: useInvalidating((paidOn: ISODate) => runsApi.paid(id, paidOn)),
    close: useInvalidating(() => runsApi.close(id)),
    reproduce: useMutation({ mutationFn: () => runsApi.reproduce(id) }),
  };
}

export const useSimulate = () => useMutation({ mutationFn: simulationApi.run });
