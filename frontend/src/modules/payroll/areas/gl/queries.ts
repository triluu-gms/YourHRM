import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { glApi, type MappingBody } from './api';

/** GL mappings and journals hang under `['pay', 'gl']`. */
export const glKeys = {
  all: ['pay', 'gl'] as const,
  mappings: (p: unknown) => ['pay', 'gl', 'mappings', p] as const,
  unmapped: (le: UUID, asOf: ISODate) => ['pay', 'gl', 'unmapped', le, asOf] as const,
  journals: (runId: UUID) => ['pay', 'gl', 'journals', runId] as const,
  journal: (id: UUID) => ['pay', 'gl', 'journal', id] as const,
};

export const useGlMappings = (params: { legalEntityId?: UUID; componentCode?: string; asOf?: ISODate }) =>
  useQuery({ queryKey: glKeys.mappings(params), queryFn: () => glApi.mappings(params) });
export const useUnmapped = (legalEntityId: UUID | undefined, asOf: ISODate) =>
  useQuery({ queryKey: glKeys.unmapped(legalEntityId ?? '', asOf), queryFn: () => glApi.unmapped(legalEntityId as UUID, asOf), enabled: !!legalEntityId });
export const useJournals = (runId: UUID | undefined) =>
  useQuery({ queryKey: glKeys.journals(runId ?? ''), queryFn: () => glApi.journals(runId as UUID), enabled: !!runId });
export const useJournal = (id: UUID | null) =>
  useQuery({ queryKey: glKeys.journal(id ?? ''), queryFn: () => glApi.journal(id as UUID), enabled: !!id });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: glKeys.all }) });
}

export const useSaveMapping = () =>
  useInvalidating((a: { id?: UUID; body: MappingBody }) => (a.id ? glApi.updateMapping(a.id, a.body) : glApi.createMapping(a.body)));
export const usePreviewJournal = () => useMutation({ mutationFn: glApi.preview });
export const useGenerateJournal = () => useInvalidating((a: { runId: UUID; postingDate?: ISODate | null }) => glApi.generate(a.runId, a.postingDate));
/** Exports mark the journal EXPORTED: refresh the list afterwards. */
export function useRefreshJournals() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: glKeys.all });
}
