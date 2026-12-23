import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  isActive,
  orgApi,
  type BatchStatus,
  type CreateBatch,
  type DelegationCreate,
  type GradeRule,
  type ItemStatus,
  type ManagerChange,
  type SeniorityChoice,
  type TemplateKey,
  type TimelineCategory,
} from './api';

export const orgKeys = {
  batches: (status?: BatchStatus) => ['people', 'org', 'mass-changes', status ?? 'all'] as const,
  batch: (id: UUID) => ['people', 'org', 'mass-change', id] as const,
  items: (id: UUID, status?: ItemStatus) => ['people', 'org', 'mass-change', id, 'items', status ?? 'all'] as const,
  timeline: (employmentId: UUID, categories: TimelineCategory[]) => ['people', 'org', 'timeline', employmentId, categories] as const,
  history: (personId: UUID) => ['people', 'org', 'history', personId] as const,
  seniority: (employmentId: UUID) => ['people', 'org', 'seniority', employmentId] as const,
  rules: ['people', 'org', 'grade-rules'] as const,
  due: (withinDays: number) => ['people', 'org', 'grade-due', withinDays] as const,
  team: (all: boolean) => ['people', 'org', 'mss-team', all] as const,
  reasons: ['people', 'org', 'mss-reasons'] as const,
  delegations: ['people', 'org', 'mss-delegations'] as const,
  lines: (employmentId: UUID) => ['people', 'org', 'lines', employmentId] as const,
};

/** Polls every 2 s while the batch runs (NFR-PPL-004 progress). */
export const useBatch = (id: UUID) =>
  useQuery({
    queryKey: orgKeys.batch(id),
    queryFn: () => orgApi.batch(id),
    refetchInterval: (q) => (q.state.data && isActive(q.state.data.status) ? 2000 : false),
  });
export const useBatches = (status?: BatchStatus) => useQuery({ queryKey: orgKeys.batches(status), queryFn: () => orgApi.batches(status) });
export const useItems = (id: UUID, status: ItemStatus | undefined, running: boolean) =>
  useQuery({
    queryKey: orgKeys.items(id, status),
    queryFn: () => orgApi.items(id, status, 0, 1000),
    refetchInterval: running ? 2000 : false,
  });

function useInvalidate() {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: ['people', 'org'] });
}

export function useCreateBatch() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (b: CreateBatch) => orgApi.createBatch(b), onSuccess: done });
}
export function useBatchAction() {
  const done = useInvalidate();
  return useMutation({
    mutationFn: ({ id, action }: { id: UUID; action: 'submit' | 'cancel' | 'rerun' }) => orgApi[action](id),
    onSuccess: done,
  });
}
export function useFixItem() {
  const done = useInvalidate();
  return useMutation({
    mutationFn: ({ id, itemId, target }: { id: UUID; itemId: UUID; target: Partial<Record<TemplateKey, UUID>> }) =>
      orgApi.fixItem(id, itemId, target),
    onSuccess: done,
  });
}
export function useSkipItem() {
  const done = useInvalidate();
  return useMutation({ mutationFn: ({ id, itemId }: { id: UUID; itemId: UUID }) => orgApi.skipItem(id, itemId), onSuccess: done });
}

export const useTimeline = (employmentId: UUID, categories: TimelineCategory[]) =>
  useQuery({ queryKey: orgKeys.timeline(employmentId, categories), queryFn: () => orgApi.timeline(employmentId, categories) });

export const useHistory = (personId: UUID) => useQuery({ queryKey: orgKeys.history(personId), queryFn: () => orgApi.history(personId) });
export const useSeniority = (employmentId: UUID) =>
  useQuery({ queryKey: orgKeys.seniority(employmentId), queryFn: () => orgApi.seniority(employmentId) });
export function useChooseSeniority(employmentId: UUID) {
  const done = useInvalidate();
  return useMutation({ mutationFn: (c: SeniorityChoice) => orgApi.chooseSeniority(employmentId, c), onSuccess: done });
}

export const useGradeRules = () => useQuery({ queryKey: orgKeys.rules, queryFn: orgApi.rules });
export const useDue = (withinDays: number) => useQuery({ queryKey: orgKeys.due(withinDays), queryFn: () => orgApi.due(withinDays) });
export function useCreateRule() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (r: Omit<GradeRule, 'id' | 'validTo'>) => orgApi.createRule(r), onSuccess: done });
}
export function usePropose() {
  const done = useInvalidate();
  return useMutation({ mutationFn: ({ withinDays, title }: { withinDays: number; title?: string }) => orgApi.propose(withinDays, title), onSuccess: done });
}

export const useTeam = (all: boolean) => useQuery({ queryKey: orgKeys.team(all), queryFn: () => orgApi.team(all) });
export const useManagerReasons = () => useQuery({ queryKey: orgKeys.reasons, queryFn: orgApi.managerReasons, staleTime: 5 * 60_000 });
export function useInitiate() {
  const done = useInvalidate();
  return useMutation({ mutationFn: ({ employmentId, change }: { employmentId: UUID; change: ManagerChange }) => orgApi.initiate(employmentId, change), onSuccess: done });
}
export const useDelegations = () => useQuery({ queryKey: orgKeys.delegations, queryFn: orgApi.delegations });
export function useDelegate() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (d: DelegationCreate) => orgApi.delegate(d), onSuccess: done });
}
export function useRevokeDelegation() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (id: UUID) => orgApi.revokeDelegation(id), onSuccess: done });
}

export const useLines = (employmentId: UUID) => useQuery({ queryKey: orgKeys.lines(employmentId), queryFn: () => orgApi.lines(employmentId) });
export function useEndLine(employmentId: UUID) {
  const done = useInvalidate();
  return useMutation({
    mutationFn: ({ key, lastDay, reason }: { key: UUID; lastDay: ISODate; reason: string }) => orgApi.endLine(employmentId, key, lastDay, reason),
    onSuccess: done,
  });
}
