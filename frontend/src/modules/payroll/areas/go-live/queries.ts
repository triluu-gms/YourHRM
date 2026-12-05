import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { ApiProblem, type ISODate, type UUID } from '@/shared/api';
import { goLiveApi, type GoldenSignoffBody, type OpeningSignoffBody, type Verification, type VerifyBody } from './api';

/** Go-live data hangs under `['pay', 'go-live']`. */
export const goLiveKeys = {
  all: ['pay', 'go-live'] as const,
  opening: (le: UUID, month: ISODate) => ['pay', 'go-live', 'opening', le, month] as const,
  comparison: (le: UUID) => ['pay', 'go-live', 'comparison', le] as const,
  golden: (version: number) => ['pay', 'go-live', 'golden', version] as const,
  policies: (p: unknown) => ['pay', 'go-live', 'policies', p] as const,
};

export const useOpeningReport = (legalEntityId: UUID | undefined, goLiveMonth: ISODate) =>
  useQuery({
    queryKey: goLiveKeys.opening(legalEntityId ?? '', goLiveMonth),
    queryFn: () => goLiveApi.openingReport(legalEntityId as UUID, goLiveMonth),
    enabled: !!legalEntityId,
  });

export const useComparisonElements = (legalEntityId: UUID | undefined) =>
  useQuery({
    queryKey: goLiveKeys.comparison(legalEntityId ?? ''),
    queryFn: () => goLiveApi.comparisonElements(legalEntityId as UUID),
    enabled: !!legalEntityId,
  });

export function useSignOffOpening() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: OpeningSignoffBody) => goLiveApi.signOffOpening(body),
    onSuccess: (report) => qc.setQueryData(goLiveKeys.opening(report.legalEntityId, report.goLiveMonth), report),
  });
}

/** The latest verification of a pack version; `null` when the version was never verified (404). */
export const useLatestVerification = (legalPackVersion: number | undefined) =>
  useQuery({
    queryKey: goLiveKeys.golden(legalPackVersion ?? 0),
    queryFn: async (): Promise<Verification | null> => {
      try {
        return await goLiveApi.latestVerification(legalPackVersion as number);
      } catch (e) {
        if (e instanceof ApiProblem && e.status === 404) return null;
        throw e;
      }
    },
    enabled: legalPackVersion != null,
  });

export function useVerifyDraft() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: VerifyBody) => goLiveApi.verify(body),
    onSuccess: (v) => qc.setQueryData(goLiveKeys.golden(v.legalPackVersion), v),
  });
}

export function useSignOffGolden(legalPackVersion: number) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: GoldenSignoffBody) => goLiveApi.signOffGolden(legalPackVersion, body),
    onSuccess: (v) => qc.setQueryData(goLiveKeys.golden(legalPackVersion), v),
  });
}

export const useRetentionPolicies = (params: { legalEntityId?: UUID; asOf?: ISODate }) =>
  useQuery({ queryKey: goLiveKeys.policies(params), queryFn: () => goLiveApi.policies(params) });

export const useArchive = () => useMutation({ mutationFn: (beforeMonth?: ISODate | null) => goLiveApi.archive(beforeMonth) });
