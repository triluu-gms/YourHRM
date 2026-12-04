import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { componentsApi, type ComponentBody, type PitSplitParams, type VersionBody } from './api';

/** Everything of this area hangs under `['pay', 'components']` so one invalidation refreshes every view. */
export const componentKeys = {
  all: ['pay', 'components'] as const,
  list: (type?: string, status?: string) => ['pay', 'components', 'list', type ?? '', status ?? ''] as const,
  asOf: (date: ISODate) => ['pay', 'components', 'as-of', date] as const,
  one: (id: UUID) => ['pay', 'components', 'one', id] as const,
  history: (id: UUID) => ['pay', 'components', 'history', id] as const,
  dependencies: (id: UUID, asOf: ISODate) => ['pay', 'components', 'dependencies', id, asOf] as const,
  pitSplit: (id: UUID, p: PitSplitParams) => ['pay', 'components', 'pit-split', id, p] as const,
};

export const useComponents = (type?: string, status?: string) =>
  useQuery({ queryKey: componentKeys.list(type, status), queryFn: () => componentsApi.list({ type, status }) });
export const useCatalogueAsOf = (date: ISODate, enabled = true) =>
  useQuery({ queryKey: componentKeys.asOf(date), queryFn: () => componentsApi.asOf(date), enabled });
export const useComponent = (id: UUID) => useQuery({ queryKey: componentKeys.one(id), queryFn: () => componentsApi.get(id) });
export const useComponentHistory = (id: UUID) =>
  useQuery({ queryKey: componentKeys.history(id), queryFn: () => componentsApi.history(id) });
export const useDependencies = (id: UUID, asOf: ISODate) =>
  useQuery({ queryKey: componentKeys.dependencies(id, asOf), queryFn: () => componentsApi.dependencies(id, asOf) });
export const usePitSplit = (id: UUID, params: PitSplitParams | null) =>
  useQuery({
    queryKey: componentKeys.pitSplit(id, params ?? {}),
    queryFn: () => componentsApi.pitSplit(id, params ?? {}),
    enabled: !!params,
    placeholderData: keepPreviousData,
    retry: false,
  });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: componentKeys.all }) });
}

export const useCreateComponent = () => useInvalidating((b: ComponentBody) => componentsApi.create(b));
export const useUpdateComponent = (id: UUID) => useInvalidating((b: ComponentBody) => componentsApi.update(id, b));
export const useSetComponentActive = (id: UUID) =>
  useInvalidating(({ active, version }: { active: boolean; version: number }) =>
    active ? componentsApi.reactivate(id, version) : componentsApi.deactivate(id, version),
  );
export const useSaveVersion = (id: UUID) =>
  useInvalidating(({ versionId, body }: { versionId?: UUID; body: VersionBody }) =>
    versionId ? componentsApi.updateVersion(id, versionId, body) : componentsApi.createVersion(id, body),
  );
export const useDeleteVersion = (id: UUID) =>
  useInvalidating(({ versionId, version }: { versionId: UUID; version: number }) =>
    componentsApi.deleteVersion(id, versionId, version),
  );
export const useActivateVersion = (id: UUID) =>
  useInvalidating(({ versionId, version, closeOpenEnded }: { versionId: UUID; version: number; closeOpenEnded: boolean }) =>
    componentsApi.activate(id, versionId, version, closeOpenEnded),
  );
export const useSupersedeVersion = (id: UUID) =>
  useInvalidating(({ versionId, validFrom }: { versionId: UUID; validFrom: ISODate }) =>
    componentsApi.supersede(id, versionId, validFrom),
  );
export const useRetireVersion = (id: UUID) =>
  useInvalidating(({ versionId, version }: { versionId: UUID; version: number }) => componentsApi.retire(id, versionId, version));
export const useCreatePresets = () =>
  useInvalidating((b: { validFrom?: ISODate | null }) => componentsApi.createPresets(b));
