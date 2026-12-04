import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { siApi, type AdjustBody, type SiDeclaration } from './api';

/** SI data hangs under `['pay', 'si']`. */
export const siKeys = {
  all: ['pay', 'si'] as const,
  history: (employmentId: UUID) => ['pay', 'si', 'history', employmentId] as const,
  years: (employmentId: UUID, asOf: ISODate) => ['pay', 'si', 'years', employmentId, asOf] as const,
  declarations: (le: UUID, month?: ISODate) => ['pay', 'si', 'declarations', le, month ?? ''] as const,
  declaration: (id: UUID) => ['pay', 'si', 'declaration', id] as const,
  c12: (le: UUID, month: ISODate) => ['pay', 'si', 'c12', le, month] as const,
};

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: siKeys.all }) });
}

export const useSiHistory = (employmentId?: UUID) =>
  useQuery({ queryKey: siKeys.history(employmentId ?? ''), queryFn: () => siApi.history(employmentId as UUID), enabled: !!employmentId });
export const useSiYears = (employmentId: UUID | undefined, asOf: ISODate) =>
  useQuery({ queryKey: siKeys.years(employmentId ?? '', asOf), queryFn: () => siApi.years(employmentId as UUID, asOf), enabled: !!employmentId });
export const useAdjustSi = () => useInvalidating(({ id, body }: { id: UUID; body: AdjustBody }) => siApi.adjust(id, body));

export const useSiDeclarations = (legalEntityId?: UUID, month?: ISODate) =>
  useQuery({
    queryKey: siKeys.declarations(legalEntityId ?? '', month),
    queryFn: () => siApi.declarations(legalEntityId as UUID, month),
    enabled: !!legalEntityId,
  });
export const useSiDeclaration = (id: UUID | null) =>
  useQuery({ queryKey: siKeys.declaration(id ?? ''), queryFn: () => siApi.declaration(id as UUID), enabled: !!id });
export const useGenerateSiDeclaration = () => useInvalidating(siApi.generate);
export const useDownloadSiDeclaration = () => useInvalidating((d: SiDeclaration) => siApi.download(d));

export const useC12 = (legalEntityId: UUID | undefined, month: ISODate | undefined, enabled: boolean) =>
  useQuery({
    queryKey: siKeys.c12(legalEntityId ?? '', month ?? ''),
    queryFn: () => siApi.c12(legalEntityId as UUID, month as ISODate),
    enabled: enabled && !!legalEntityId && !!month,
  });
