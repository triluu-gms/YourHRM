import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { orgChartApi, reorgApi, type ChangeRequest, type MappingRequest, type PackageRequest } from './api';

export const reorgKeys = {
  all: ['core', 'reorg-packages'] as const,
  list: (status?: string) => ['core', 'reorg-packages', 'list', status] as const,
  detail: (id: UUID) => ['core', 'reorg-packages', 'detail', id] as const,
  candidates: (id: UUID) => ['core', 'reorg-packages', 'candidates', id] as const,
  orgChart: (params: { asOf?: ISODate; root?: UUID; positions?: boolean }) => ['core', 'org-chart', params] as const,
};

export function useReorgPackages(status?: string) {
  return useQuery({ queryKey: reorgKeys.list(status), queryFn: () => reorgApi.list(status) });
}

export function useReorgPackage(id: UUID) {
  return useQuery({ queryKey: reorgKeys.detail(id), queryFn: () => reorgApi.get(id) });
}

export function useMappingCandidates(id: UUID, enabled: boolean) {
  return useQuery({ queryKey: reorgKeys.candidates(id), queryFn: () => reorgApi.mappingCandidates(id), enabled });
}

export function useOrgChart(params: { asOf?: ISODate; root?: UUID; positions?: boolean }) {
  return useQuery({ queryKey: reorgKeys.orgChart(params), queryFn: () => orgChartApi.chart(params) });
}

/** Every package write refreshes the lists, the detail, the candidates and the org tree it may have changed. */
function useInvalidate() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: reorgKeys.all });
    void qc.invalidateQueries({ queryKey: ['core', 'org-chart'] });
  };
}

export function useCreateReorgPackage() {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: PackageRequest) => reorgApi.create(body), onSuccess: invalidate });
}

export function useUpdateReorgPackage(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: (body: PackageRequest) => reorgApi.update(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}

export function useAddReorgChange(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: ChangeRequest) => reorgApi.addChange(id, body), onSuccess: invalidate });
}

export function useRemoveReorgChange(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (changeId: UUID) => reorgApi.removeChange(id, changeId), onSuccess: invalidate });
}

export function useSaveMappings(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: (mappings: MappingRequest[]) => reorgApi.saveMappings(id, mappings),
    onSuccess: invalidate,
  });
}

export function useAutoMap(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: () => reorgApi.autoMap(id), onSuccess: invalidate });
}

export function useImpact(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: () => reorgApi.impact(id), onSuccess: invalidate });
}

export function useSubmitReorg(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: (body: { retroReason?: string | null; version: number }) => reorgApi.submit(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}

export function useCancelReorg(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: (body: { reason: string; version: number }) => reorgApi.cancel(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}

export function useActivateReorg(id: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: () => reorgApi.activate(id), onSuccess: invalidate, onError: invalidate });
}
