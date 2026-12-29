import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  offboardingApi,
  postSeparationApi,
  type AssetRequest,
  type ExitInterviewRequest,
  type HandoverRequest,
  type NewObligationRequest,
} from './offboardingApi';
import { separationKeys } from './queries';

export const offboardingKeys = {
  overview: (separationId: UUID) => ['people', 'separations', 'offboarding', separationId] as const,
  postSeparation: (separationId: UUID) => ['people', 'separations', 'post-separation', separationId] as const,
  openObligations: (overdueOnly: boolean) => ['people', 'separations', 'post-separation', 'open', overdueOnly] as const,
  mine: ['people', 'me', 'exit-interview'] as const,
};

/** Everything below `['people','separations']` (detail, offboarding, post-separation, work list). */
function useRefresh() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: separationKeys.all });
    void qc.invalidateQueries({ queryKey: ['people', 'checklists'] });
  };
}

// ------------------------------------------------------------------------------------------------ offboarding

export function useOffboarding(separationId: UUID, enabled = true) {
  return useQuery({ queryKey: offboardingKeys.overview(separationId), queryFn: () => offboardingApi.overview(separationId), enabled });
}

export function useAddAsset(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: (body: AssetRequest) => offboardingApi.addAsset(separationId, body), onSuccess: refresh });
}

export function useUpdateAsset(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: ({ assetId, body }: { assetId: UUID; body: AssetRequest }) => offboardingApi.updateAsset(separationId, assetId, body),
    onSuccess: refresh,
    onError: refresh,
  });
}

export function useSaveHandover(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: (body: HandoverRequest) => offboardingApi.saveHandover(separationId, body), onSuccess: refresh });
}

export function useSignHandover(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: (form: FormData) => offboardingApi.signHandover(separationId, form), onSuccess: refresh });
}

export function useRecordExitInterview(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: (body: ExitInterviewRequest) => offboardingApi.recordExitInterview(separationId, body), onSuccess: refresh });
}

export function useInviteExitInterview(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: () => offboardingApi.inviteExitInterview(separationId), onSuccess: refresh });
}

// ----------------------------------------------------------------------------------------------------- ESS

export function useMyExitInterview() {
  return useQuery({ queryKey: offboardingKeys.mine, queryFn: offboardingApi.myExitInterview });
}

export function useSubmitMyExitInterview() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: ExitInterviewRequest) => offboardingApi.submitMyExitInterview(body),
    onSuccess: (v) => qc.setQueryData(offboardingKeys.mine, v),
  });
}

// --------------------------------------------------------------------------------------------- post-separation

export function usePostSeparation(separationId: UUID, enabled = true) {
  return useQuery({ queryKey: offboardingKeys.postSeparation(separationId), queryFn: () => postSeparationApi.overview(separationId), enabled });
}

export function useOpenObligations(overdueOnly: boolean) {
  return useQuery({ queryKey: offboardingKeys.openObligations(overdueOnly), queryFn: () => postSeparationApi.openList(overdueOnly) });
}

export function useAddObligation(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: (body: NewObligationRequest) => postSeparationApi.add(separationId, body), onSuccess: refresh });
}

export function useSetRehire(separationId: UUID) {
  const refresh = useRefresh();
  return useMutation({ mutationFn: (eligible: boolean) => postSeparationApi.setRehire(separationId, eligible), onSuccess: refresh });
}

export function useRecordObligationRequest() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: ({ id, version, requestedOn }: { id: UUID; version: number; requestedOn?: ISODate | null }) =>
      postSeparationApi.request(id, version, requestedOn),
    onSuccess: refresh,
    onError: refresh,
  });
}

/** Uploads the evidence first (if any), then completes the obligation with that document. */
export function useCompleteObligation() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: async ({ id, version, doneOn, note, file }: { id: UUID; version: number; doneOn?: ISODate | null; note?: string | null; file?: File | null }) => {
      let documentId: UUID | null = null;
      if (file) {
        const form = new FormData();
        form.append('file', file);
        documentId = (await postSeparationApi.upload(id, form)).id;
      }
      return postSeparationApi.complete(id, { doneOn: doneOn ?? null, documentId, note: note ?? null, version });
    },
    onSuccess: refresh,
    onError: refresh,
  });
}

export function useWaiveObligation() {
  const refresh = useRefresh();
  return useMutation({
    mutationFn: ({ id, version, note }: { id: UUID; version: number; note: string }) => postSeparationApi.waive(id, version, note),
    onSuccess: refresh,
    onError: refresh,
  });
}
