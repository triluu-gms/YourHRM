import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  selectionApi,
  type CreateInterview,
  type OfferDraft,
  type OfferResponse,
  type Period,
  type ScorecardInput,
} from './api';

/** Everything of this area hangs under `['rec', 'selection']` so one invalidation refreshes every view. */
export const selectionKeys = {
  all: ['rec', 'selection'] as const,
  interviews: (applicationId: UUID) => ['rec', 'selection', 'interviews', applicationId] as const,
  scorecards: (interviewId: UUID) => ['rec', 'selection', 'scorecards', interviewId] as const,
  myInterviews: () => ['rec', 'selection', 'my-interviews'] as const,
  myInterview: (id: UUID) => ['rec', 'selection', 'my-interview', id] as const,
  myScorecards: (id: UUID) => ['rec', 'selection', 'my-scorecards', id] as const,
  assessments: (applicationId: UUID) => ['rec', 'selection', 'assessments', applicationId] as const,
  offers: (applicationId: UUID) => ['rec', 'selection', 'offers', applicationId] as const,
  offer: (id: UUID) => ['rec', 'selection', 'offer', id] as const,
  offerAnalytics: (p: Period) => ['rec', 'selection', 'offer-analytics', p] as const,
  interviewerActivity: (p: Period) => ['rec', 'selection', 'interviewer-activity', p] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: selectionKeys.all });
}

export const useInterviews = (applicationId: UUID, enabled = true) =>
  useQuery({ queryKey: selectionKeys.interviews(applicationId), queryFn: () => selectionApi.interviews(applicationId), enabled });
export const useScorecards = (interviewId: UUID | null) =>
  useQuery({
    queryKey: selectionKeys.scorecards(interviewId ?? ''),
    queryFn: () => selectionApi.scorecards(interviewId as UUID),
    enabled: !!interviewId,
  });
export const useMyInterviews = () => useQuery({ queryKey: selectionKeys.myInterviews(), queryFn: selectionApi.myInterviews });
export const useMyInterview = (id: UUID) =>
  useQuery({ queryKey: selectionKeys.myInterview(id), queryFn: () => selectionApi.myInterview(id) });
export const useMyScorecards = (id: UUID) =>
  useQuery({ queryKey: selectionKeys.myScorecards(id), queryFn: () => selectionApi.myScorecards(id) });
export const useAssessments = (applicationId: UUID, enabled = true) =>
  useQuery({ queryKey: selectionKeys.assessments(applicationId), queryFn: () => selectionApi.assessments(applicationId), enabled });
export const useOffers = (applicationId: UUID, enabled = true) =>
  useQuery({ queryKey: selectionKeys.offers(applicationId), queryFn: () => selectionApi.offers(applicationId), enabled });
export const useOffer = (id: UUID) => useQuery({ queryKey: selectionKeys.offer(id), queryFn: () => selectionApi.offer(id) });
export const useOfferAnalytics = (p: Period) =>
  useQuery({ queryKey: selectionKeys.offerAnalytics(p), queryFn: () => selectionApi.offerAnalytics(p) });
export const useInterviewerActivity = (p: Period) =>
  useQuery({ queryKey: selectionKeys.interviewerActivity(p), queryFn: () => selectionApi.interviewerActivity(p) });

export function useInterviewActions(applicationId: UUID) {
  const invalidate = useInvalidate();
  return {
    create: useMutation({ mutationFn: (b: CreateInterview) => selectionApi.createInterview(applicationId, b), onSuccess: invalidate }),
    cancel: useMutation({
      mutationFn: (v: { id: UUID; reasonCode: string }) => selectionApi.cancelInterview(v.id, v.reasonCode),
      onSuccess: invalidate,
    }),
    complete: useMutation({ mutationFn: (id: UUID) => selectionApi.completeInterview(id), onSuccess: invalidate }),
  };
}

export function useScorecardActions(interviewId: UUID) {
  const invalidate = useInvalidate();
  return {
    save: useMutation({ mutationFn: (b: ScorecardInput) => selectionApi.saveScorecard(interviewId, b), onSuccess: invalidate }),
    submit: useMutation({ mutationFn: (b: ScorecardInput) => selectionApi.submitScorecard(interviewId, b), onSuccess: invalidate }),
    respond: useMutation({ mutationFn: (r: string) => selectionApi.respondInvitation(interviewId, r), onSuccess: invalidate }),
  };
}

export function useCreateOffer(applicationId: UUID) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (b: OfferDraft) => selectionApi.createOffer(applicationId, b), onSuccess: invalidate });
}

export function useOfferActions(id: UUID) {
  const invalidate = useInvalidate();
  return {
    update: useMutation({ mutationFn: (b: OfferDraft) => selectionApi.updateOffer(id, b), onSuccess: invalidate }),
    action: useMutation({
      mutationFn: (a: 'simulate' | 'submit' | 'letter' | 'send' | 'withdraw') => selectionApi.offerAction(id, a),
      onSuccess: invalidate,
    }),
    respond: useMutation({
      mutationFn: (b: { response: OfferResponse; declineReasonCode?: string | null; comment?: string | null }) =>
        selectionApi.respondOffer(id, b),
      onSuccess: invalidate,
    }),
    renege: useMutation({ mutationFn: (reason: string) => selectionApi.renegeOffer(id, reason), onSuccess: invalidate }),
  };
}
