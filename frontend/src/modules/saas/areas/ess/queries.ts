import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { essApi, type SelfRequest } from './api';

/** ESS data of the SaaS module hangs under `['saas', 'ess']`. */
export const essKeys = {
  all: ['saas', 'ess'] as const,
  consents: ['saas', 'ess', 'consents'] as const,
  requests: ['saas', 'ess', 'requests'] as const,
};

export const useMyConsents = () => useQuery({ queryKey: essKeys.consents, queryFn: essApi.consents });

export const useMyRequests = () => useQuery({ queryKey: essKeys.requests, queryFn: essApi.requests });

export function useGiveConsent() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ purpose, noticeVersion }: { purpose: string; noticeVersion: number }) =>
      essApi.giveConsent(purpose, noticeVersion),
    onSuccess: () => qc.invalidateQueries({ queryKey: essKeys.consents }),
  });
}

export function useWithdrawConsent() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (purpose: string) => essApi.withdrawConsent(purpose),
    onSuccess: () => qc.invalidateQueries({ queryKey: essKeys.consents }),
  });
}

export function useOpenRequest() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: SelfRequest) => essApi.openRequest(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: essKeys.requests }),
  });
}

export const useMyExport = () => useMutation({ mutationFn: (id: UUID) => essApi.myExport(id) });

export const useLogoutEverywhere = () => useMutation({ mutationFn: essApi.logoutEverywhere });

export const myIdentityKey = ['saas', 'ess', 'identity'] as const;

export const useMyIdentity = () => useQuery({ queryKey: myIdentityKey, queryFn: essApi.me });

export function useEndSession() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (sessionId: string) => essApi.endSession(sessionId),
    onSuccess: (identity) => qc.setQueryData(myIdentityKey, identity),
  });
}
