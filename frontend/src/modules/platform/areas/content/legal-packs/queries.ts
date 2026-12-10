import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { legalPacksApi, type CreatePack, type NewDefinition, type NewValue, type PackView } from './api';

export const legalPackKeys = {
  all: ['platform', 'legal-packs'] as const,
  list: () => ['platform', 'legal-packs', 'list'] as const,
  definitions: () => ['platform', 'legal-packs', 'definitions'] as const,
  pack: (id: UUID) => ['platform', 'legal-packs', 'pack', id] as const,
};

export const usePacks = () => useQuery({ queryKey: legalPackKeys.list(), queryFn: legalPacksApi.list });
export const useDefinitions = () => useQuery({ queryKey: legalPackKeys.definitions(), queryFn: legalPacksApi.definitions });
export const usePack = (id: UUID | undefined) =>
  useQuery({ queryKey: legalPackKeys.pack(id ?? ''), queryFn: () => legalPacksApi.get(id as UUID), enabled: !!id });

export function useDefine() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: NewDefinition) => legalPacksApi.define(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: legalPackKeys.definitions() }),
  });
}

export function useCreatePack() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: CreatePack) => legalPacksApi.create(body),
    onSuccess: (p) => {
      qc.setQueryData(legalPackKeys.pack(p.id), p);
      void qc.invalidateQueries({ queryKey: legalPackKeys.list() });
    },
  });
}

/** Every pack mutation returns the pack: refresh it in the cache and the list. */
function usePackMutation<A>(id: UUID, fn: (a: A) => Promise<PackView>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (p) => {
      qc.setQueryData(legalPackKeys.pack(id), p);
      void qc.invalidateQueries({ queryKey: legalPackKeys.list() });
    },
  });
}

export const useAddValue = (id: UUID) => usePackMutation(id, (v: NewValue) => legalPacksApi.addValue(id, v));
export const useDeleteValue = (id: UUID) => usePackMutation(id, (valueId: UUID) => legalPacksApi.deleteValue(id, valueId));
export const useSubmitForTest = (id: UUID) => usePackMutation(id, (ref: string) => legalPacksApi.submitForTest(id, ref));
export const useReturnToDraft = (id: UUID) => usePackMutation(id, () => legalPacksApi.returnToDraft(id));
export const useApprove = (id: UUID) => usePackMutation(id, () => legalPacksApi.approve(id));

export function usePublish(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => legalPacksApi.publish(id),
    onSuccess: (r) => {
      qc.setQueryData(legalPackKeys.pack(id), r.pack);
      void qc.invalidateQueries({ queryKey: legalPackKeys.all });
    },
  });
}

export function useSeed(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (seed: string) => legalPacksApi.seedBundled(id, seed),
    onSuccess: () => qc.invalidateQueries({ queryKey: legalPackKeys.all }),
  });
}
