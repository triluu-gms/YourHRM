import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { compensationApi, structuresApi, type BandBody, type Criteria, type LineBody, type ScaleBody, type StepBody, type StructureBody } from './api';

/** Structures, pay scales and bands hang under `['pay', 'compensation']`. */
export const compKeys = {
  all: ['pay', 'compensation'] as const,
  structures: (status?: string) => ['pay', 'compensation', 'structures', status ?? ''] as const,
  structure: (id: UUID) => ['pay', 'compensation', 'structure', id] as const,
  resolve: (p: unknown) => ['pay', 'compensation', 'resolve', p] as const,
  scales: (status?: string) => ['pay', 'compensation', 'scales', status ?? ''] as const,
  scale: (id: UUID) => ['pay', 'compensation', 'scale', id] as const,
  steps: (id: UUID, asOf?: ISODate) => ['pay', 'compensation', 'steps', id, asOf ?? ''] as const,
  bands: (gradeId?: UUID) => ['pay', 'compensation', 'bands', gradeId ?? ''] as const,
};

export const useStructures = (status?: string) =>
  useQuery({ queryKey: compKeys.structures(status), queryFn: () => structuresApi.list(status) });
export const useStructure = (id: UUID) => useQuery({ queryKey: compKeys.structure(id), queryFn: () => structuresApi.get(id) });
export const useResolve = (params: (Criteria & { employmentId?: UUID | null; date?: ISODate }) | null) =>
  useQuery({
    queryKey: compKeys.resolve(params),
    queryFn: () => structuresApi.resolve(params ?? {}),
    enabled: !!params,
    retry: false,
  });
export const useScales = (status?: string) => useQuery({ queryKey: compKeys.scales(status), queryFn: () => compensationApi.scales(status) });
export const useScale = (id: UUID) => useQuery({ queryKey: compKeys.scale(id), queryFn: () => compensationApi.scale(id) });
export const useSteps = (id: UUID, asOf?: ISODate) =>
  useQuery({ queryKey: compKeys.steps(id, asOf), queryFn: () => compensationApi.steps(id, asOf) });
export const useBands = (gradeId?: UUID) => useQuery({ queryKey: compKeys.bands(gradeId), queryFn: () => compensationApi.bands(gradeId) });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: compKeys.all }) });
}

export const useSaveStructure = () =>
  useInvalidating(({ id, body }: { id?: UUID; body: StructureBody }) => (id ? structuresApi.update(id, body) : structuresApi.create(body)));
export const useSaveLines = (id: UUID) =>
  useInvalidating(({ lines, version }: { lines: LineBody[]; version: number }) => structuresApi.lines(id, lines, version));
export const useStructureStatus = (id: UUID) =>
  useInvalidating(({ status, version }: { status: 'ACTIVE' | 'INACTIVE'; version: number }) => structuresApi.status(id, status, version));
export const useSaveScale = () =>
  useInvalidating(({ id, body }: { id?: UUID; body: ScaleBody }) => (id ? compensationApi.updateScale(id, body) : compensationApi.createScale(body)));
export const useAddStep = (id: UUID) => useInvalidating((b: StepBody) => compensationApi.addStep(id, b));
export const useAddBand = () => useInvalidating((b: BandBody) => compensationApi.addBand(b));
