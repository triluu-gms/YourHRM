import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { essKeys } from './queries';
import { essRequestsApi, type MyCorrectionBody, type MyOvertimeBody } from './requestsApi';

const key = (...parts: unknown[]) => [...essKeys.all, ...parts] as const;

export const useRequestableCodes = (lang: string, enabled = true) =>
  useQuery({ queryKey: key('requestable-codes', lang), queryFn: () => essRequestsApi.requestableCodes(lang), enabled, staleTime: 5 * 60_000 });

export const useMyOvertimeRequests = (p: { employmentId?: UUID; from: ISODate; to: ISODate }, enabled: boolean) =>
  useQuery({
    queryKey: key('overtime-requests', p),
    queryFn: () => essRequestsApi.overtimeRequests(p),
    enabled,
    placeholderData: keepPreviousData,
  });

/** Every ESS read (requests, timesheet day, caps) may change after a request: refresh them all. */
function useInvalidateMe() {
  const qc = useQueryClient();
  return () => qc.invalidateQueries({ queryKey: essKeys.all });
}

export function useRequestMyCorrection() {
  const invalidate = useInvalidateMe();
  return useMutation({ mutationFn: (body: MyCorrectionBody) => essRequestsApi.requestCorrection(body), onSuccess: invalidate });
}

export function useRegisterOvertime() {
  const invalidate = useInvalidateMe();
  return useMutation({ mutationFn: (body: MyOvertimeBody) => essRequestsApi.registerOvertime(body), onSuccess: invalidate });
}

export function useConsentOvertime() {
  const invalidate = useInvalidateMe();
  return useMutation({ mutationFn: (id: UUID) => essRequestsApi.consent(id), onSuccess: invalidate });
}

export function useDeclineOvertime() {
  const invalidate = useInvalidateMe();
  return useMutation({
    mutationFn: ({ id, reason }: { id: UUID; reason?: string }) => essRequestsApi.decline(id, reason),
    onSuccess: invalidate,
  });
}
