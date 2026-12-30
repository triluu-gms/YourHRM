import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  appraisalApi,
  type AppraisalActor,
  type CalibrateInput,
  type CheckinInput,
  type CycleGoalInput,
  type CycleInput,
  type CyclePhase,
  type GoalItem,
  type KpiInput,
  type ReviewInput,
  type SessionInput,
  type TemplateInput,
} from './api';

export const appraisalKeys = {
  all: ['people', 'appraisal'] as const,
  cycles: ['people', 'appraisal', 'cycles'] as const,
  templates: ['people', 'appraisal', 'templates'] as const,
  mine: ['people', 'appraisal', 'mine'] as const,
  kpis: ['people', 'appraisal', 'kpis'] as const,
  cycle: (id: UUID) => ['people', 'appraisal', 'cycle', id] as const,
  cycleAppraisals: (id: UUID) => ['people', 'appraisal', 'cycle', id, 'appraisals'] as const,
  cycleGoals: (id: UUID) => ['people', 'appraisal', 'cycle', id, 'goals'] as const,
  distribution: (id: UUID) => ['people', 'appraisal', 'cycle', id, 'distribution'] as const,
  sessions: (id: UUID) => ['people', 'appraisal', 'cycle', id, 'sessions'] as const,
  team: (includeClosed: boolean) => ['people', 'appraisal', 'team', { includeClosed }] as const,
  detail: (actor: AppraisalActor, id: UUID) => ['people', 'appraisal', 'detail', actor, id] as const,
};

export const useCycles = () => useQuery({ queryKey: appraisalKeys.cycles, queryFn: appraisalApi.cycles });
export const useTemplates = () => useQuery({ queryKey: appraisalKeys.templates, queryFn: appraisalApi.templates });
export const useMyAppraisals = () => useQuery({ queryKey: appraisalKeys.mine, queryFn: appraisalApi.myAppraisals });
export const useKpis = (enabled = true) => useQuery({ queryKey: appraisalKeys.kpis, queryFn: () => appraisalApi.kpis(), enabled });
export const useMyKpis = (enabled = true) =>
  useQuery({ queryKey: [...appraisalKeys.all, 'my-kpis'], queryFn: appraisalApi.myKpis, enabled });
export const useMyCycleGoals = (id: UUID, enabled = true) =>
  useQuery({ queryKey: [...appraisalKeys.all, 'my-cycle-goals', id], queryFn: () => appraisalApi.myCycleGoals(id), enabled });
export const useCycle = (id: UUID) => useQuery({ queryKey: appraisalKeys.cycle(id), queryFn: () => appraisalApi.cycle(id) });
export const useCycleAppraisals = (id: UUID) =>
  useQuery({ queryKey: appraisalKeys.cycleAppraisals(id), queryFn: () => appraisalApi.cycleAppraisals(id) });
export const useCycleGoals = (id: UUID, enabled = true) =>
  useQuery({ queryKey: appraisalKeys.cycleGoals(id), queryFn: () => appraisalApi.cycleGoals(id), enabled });
export const useDistribution = (id: UUID, enabled = true) =>
  useQuery({ queryKey: appraisalKeys.distribution(id), queryFn: () => appraisalApi.distribution(id), enabled });
export const useCalibrationSessions = (id: UUID, enabled = true) =>
  useQuery({ queryKey: appraisalKeys.sessions(id), queryFn: () => appraisalApi.sessions(id), enabled });
export const useTeamAppraisals = (includeClosed: boolean) =>
  useQuery({ queryKey: appraisalKeys.team(includeClosed), queryFn: () => appraisalApi.team(includeClosed) });
export const useAppraisalDetail = (actor: AppraisalActor, id: UUID) =>
  useQuery({ queryKey: appraisalKeys.detail(actor, id), queryFn: () => appraisalApi.detail(actor, id) });

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: appraisalKeys.all });
}

export function useCreateCycle() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (body: CycleInput) => appraisalApi.createCycle(body), onSuccess: done });
}

export function useLaunchCycle() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; version: number }) => appraisalApi.launch(v.id, v.version), onSuccess: done });
}

export function useAdvanceCycle() {
  const done = useInvalidate();
  return useMutation({
    mutationFn: (v: { id: UUID; phase: CyclePhase; version: number }) => appraisalApi.advance(v.id, v.phase, v.version),
    onSuccess: done,
  });
}

export function useAcknowledge() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; comment?: string }) => appraisalApi.acknowledge(v.id, v.comment), onSuccess: done });
}

/** One mutation hook per call; every success refreshes the whole appraisal cache (small lists). */
function useAppraisalMutation<V, R>(fn: (v: V) => Promise<R>) {
  const done = useInvalidate();
  return useMutation({ mutationFn: fn, onSuccess: done });
}

export const useSaveTemplate = () =>
  useAppraisalMutation((v: { id?: UUID; body: TemplateInput }) =>
    v.id ? appraisalApi.updateTemplate(v.id, v.body) : appraisalApi.createTemplate(v.body),
  );
export const useSaveKpi = () =>
  useAppraisalMutation((v: { id?: UUID; body: KpiInput }) => (v.id ? appraisalApi.updateKpi(v.id, v.body) : appraisalApi.createKpi(v.body)));
export const useCancelCycle = () => useAppraisalMutation((v: { id: UUID; version: number }) => appraisalApi.cancelCycle(v.id, v.version));
export const useFinaliseCycle = () => useAppraisalMutation((v: { id: UUID; version: number }) => appraisalApi.finaliseCycle(v.id, v.version));
export const useAddCycleGoal = () => useAppraisalMutation((v: { id: UUID; body: CycleGoalInput }) => appraisalApi.addCycleGoal(v.id, v.body));
export const useCascadeGoal = () =>
  useAppraisalMutation((v: { id: UUID; goalId: UUID; weight?: number | null }) => appraisalApi.cascade(v.id, v.goalId, v.weight));
export const useOpenSession = () => useAppraisalMutation((v: { id: UUID; body: SessionInput }) => appraisalApi.openSession(v.id, v.body));
export const useCloseSession = () =>
  useAppraisalMutation((v: { sessionId: UUID; notes?: string | null }) => appraisalApi.closeSession(v.sessionId, v.notes));
export const useCalibrate = () => useAppraisalMutation((v: { appraisalId: UUID; body: CalibrateInput }) => appraisalApi.calibrate(v.appraisalId, v.body));
export const useSaveGoals = (actor: AppraisalActor) =>
  useAppraisalMutation((v: { id: UUID; goals: GoalItem[]; version: number }) => appraisalApi.saveGoals(actor, v.id, v.goals, v.version));
export const useSubmitGoals = (actor: AppraisalActor) =>
  useAppraisalMutation((v: { id: UUID; version: number }) => appraisalApi.submitGoals(actor, v.id, v.version));
export const useCheckin = (actor: AppraisalActor) =>
  useAppraisalMutation((v: { id: UUID; goalId: UUID; body: CheckinInput }) => appraisalApi.checkin(actor, v.id, v.goalId, v.body));
export const useReview = (actor: AppraisalActor) =>
  useAppraisalMutation((v: { id: UUID; body: ReviewInput; submit: boolean }) =>
    v.submit ? appraisalApi.submitReview(actor, v.id, v.body) : appraisalApi.saveReview(actor, v.id, v.body),
  );
export const useReopenGoals = () =>
  useAppraisalMutation((v: { id: UUID; reason: string; version: number }) => appraisalApi.reopenGoals(v.id, v.reason, v.version));
export const useRemovePeer = () => useAppraisalMutation((v: { id: UUID; reviewId: UUID }) => appraisalApi.removePeer(v.id, v.reviewId));
export const useMyPeerReviews = () => useQuery({ queryKey: [...appraisalKeys.all, 'my-peer-reviews'], queryFn: appraisalApi.myPeerReviews });
export const useMyPeerReview = (reviewId: UUID) =>
  useQuery({ queryKey: [...appraisalKeys.all, 'my-peer-review', reviewId], queryFn: () => appraisalApi.myPeerReview(reviewId) });
export const useSavePeerReview = () =>
  useAppraisalMutation((v: { appraisalId: UUID; body: ReviewInput; submit: boolean }) => appraisalApi.savePeerReview(v.appraisalId, v.body, v.submit));
export const useAddPeers = () => useAppraisalMutation((v: { id: UUID; employmentIds: UUID[] }) => appraisalApi.addPeers(v.id, v.employmentIds));
export const useCancelAppraisal = () => useAppraisalMutation((v: { id: UUID; version: number }) => appraisalApi.cancelAppraisal(v.id, v.version));
export const useFinaliseProbation = () =>
  useAppraisalMutation((v: { id: UUID; version: number }) => appraisalApi.finaliseProbation(v.id, v.version));
