import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { runControlApi, type BonusRuleBody, type ScopedRunBody } from './api';

/** Dev2 pay-p2 data hangs under `['pay', 'run-control']`; changes also refresh the runs. */
export const runControlKeys = {
  all: ['pay', 'run-control'] as const,
  scope: (runId: UUID) => ['pay', 'run-control', 'scope', runId] as const,
  reversals: (runId: UUID) => ['pay', 'run-control', 'reversals', runId] as const,
  closePreview: (runId: UUID) => ['pay', 'run-control', 'close-preview', runId] as const,
  closeCatalogue: ['pay', 'run-control', 'close-catalogue'] as const,
  closeRules: ['pay', 'run-control', 'close-rules'] as const,
  bonusRules: ['pay', 'run-control', 'bonus-rules'] as const,
  eligibility: (id: UUID, year: number, le?: UUID | null) => ['pay', 'run-control', 'eligibility', id, year, le ?? ''] as const,
};

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: runControlKeys.all });
      void qc.invalidateQueries({ queryKey: ['pay', 'runs'] });
    },
  });
}

export const useRunScope = (runId: UUID) => useQuery({ queryKey: runControlKeys.scope(runId), queryFn: () => runControlApi.scope(runId) });
export const useReversals = (runId: UUID) =>
  useQuery({ queryKey: runControlKeys.reversals(runId), queryFn: () => runControlApi.reversals(runId) });
export const useClosePreview = (runId: UUID, enabled: boolean) =>
  useQuery({ queryKey: runControlKeys.closePreview(runId), queryFn: () => runControlApi.closePreview(runId), enabled });
export const useCloseCatalogue = () => useQuery({ queryKey: runControlKeys.closeCatalogue, queryFn: runControlApi.closeCatalogue });
export const useCloseRules = () => useQuery({ queryKey: runControlKeys.closeRules, queryFn: runControlApi.closeRules });
export const useBonusRules = () => useQuery({ queryKey: runControlKeys.bonusRules, queryFn: runControlApi.bonusRules });
export const useEligibility = (id: UUID | null, year: number, le?: UUID | null) =>
  useQuery({
    queryKey: runControlKeys.eligibility(id ?? '', year, le),
    queryFn: () => runControlApi.eligibility(id as UUID, year, le),
    enabled: !!id,
  });

export const useCreateScopedRun = () => useInvalidating((b: ScopedRunBody) => runControlApi.createScoped(b));
export const useRequestReversal = (runId: UUID) => useInvalidating((reason: string) => runControlApi.requestReversal(runId, reason));
export const useWithdrawReversal = (runId: UUID) => useInvalidating((id: UUID) => runControlApi.withdrawReversal(runId, id));
export const useSaveCloseRule = () =>
  useInvalidating((b: { legalEntityId?: UUID | null; ruleCode: string; level: string; maxCount?: number; version?: number }) =>
    runControlApi.saveCloseRule(b),
  );
export const useSaveBonusRule = () =>
  useInvalidating(({ id, body }: { id?: UUID; body: BonusRuleBody }) =>
    id ? runControlApi.updateBonusRule(id, body) : runControlApi.createBonusRule(body),
  );
export const useComputeEligibility = (id: UUID) =>
  useInvalidating((b: { year: number; referenceDate?: ISODate | null; legalEntityId?: UUID | null }) => runControlApi.computeEligibility(id, b));
export const useApplyEligibility = (id: UUID) =>
  useInvalidating((b: { year: number; legalEntityId?: UUID | null; payPeriodId: UUID }) => runControlApi.applyEligibility(id, b));
