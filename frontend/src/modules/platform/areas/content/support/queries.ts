import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { supportApi, type BreakGlass, type BreakGlassRequestBody, type GrantRequest, type ImpersonationStart, type StatusChange } from './api';

export const supportKeys = {
  grants: (p: unknown) => ['platform', 'support', 'grants', p] as const,
  tickets: (p: unknown) => ['platform', 'support', 'tickets', p] as const,
  ticket: (tenantId: UUID, id: UUID) => ['platform', 'support', 'ticket', tenantId, id] as const,
};

export const useMyGrants = (params: { tenantId?: UUID; status?: string }) =>
  useQuery({ queryKey: supportKeys.grants(params), queryFn: () => supportApi.myGrants(params) });

export function useRequestGrant() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: GrantRequest) => supportApi.requestGrant(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['platform', 'support', 'grants'] }),
  });
}

export function useEndGrant() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ tenantId, id }: { tenantId: UUID; id: UUID }) => supportApi.endGrant(tenantId, id),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['platform', 'support', 'grants'] }),
  });
}

export const useBreakGlass = () => useMutation({ mutationFn: (body: BreakGlass) => supportApi.breakGlass(body) });

const impKey = (tenantId: UUID, id: UUID) => ['platform', 'support', 'impersonation', tenantId, id] as const;

export const useImpersonations = (tenantId: UUID, id: UUID, enabled: boolean) =>
  useQuery({ queryKey: impKey(tenantId, id), queryFn: () => supportApi.impersonations(tenantId, id), enabled });

/** Starts ("view as") or ends the impersonation session of a grant (BR-SAAS-035). */
export function useImpersonationCommand(tenantId: UUID, id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: ImpersonationStart | null) =>
      body ? supportApi.startImpersonation(tenantId, id, body) : supportApi.endImpersonation(tenantId, id),
    onSuccess: () => qc.invalidateQueries({ queryKey: impKey(tenantId, id) }),
  });
}

const BG_KEY = ['platform', 'support', 'break-glass'] as const;

export const useBreakGlassRequests = (status?: string) =>
  useQuery({ queryKey: [...BG_KEY, status ?? ''], queryFn: () => supportApi.breakGlassRequests(status), refetchInterval: 30_000 });

/** Request / approve / reject / cancel / end a break-glass access; every change refreshes the list. */
export function useBreakGlassCommand() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (c: { kind: 'request'; body: BreakGlassRequestBody } | { kind: 'approve' | 'reject' | 'review'; id: UUID; note?: string } | { kind: 'cancel' | 'end'; id: UUID }) => {
      switch (c.kind) {
        case 'request':
          return supportApi.requestBreakGlass(c.body);
        case 'approve':
        case 'reject':
          return supportApi.decideBreakGlass(c.id, c.kind, c.note);
        case 'review':
          return supportApi.reviewBreakGlass(c.id, c.note ?? '');
        case 'cancel':
          return supportApi.cancelBreakGlass(c.id);
        default:
          return supportApi.endBreakGlass(c.id);
      }
    },
    onSuccess: () => qc.invalidateQueries({ queryKey: BG_KEY }),
  });
}

export const useTickets = (params: { openOnly: boolean; tenantId?: UUID }) =>
  useQuery({ queryKey: supportKeys.tickets(params), queryFn: () => supportApi.tickets(params), refetchInterval: 60_000 });

export const useTicket = (tenantId: UUID | undefined, id: UUID | undefined) =>
  useQuery({
    queryKey: supportKeys.ticket(tenantId ?? '', id ?? ''),
    queryFn: () => supportApi.ticket(tenantId as UUID, id as UUID),
    enabled: !!tenantId && !!id,
  });

export function useRespond(tenantId: UUID, id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: StatusChange) => supportApi.respond(tenantId, id, body),
    onSuccess: (v) => {
      qc.setQueryData(supportKeys.ticket(tenantId, id), v);
      void qc.invalidateQueries({ queryKey: ['platform', 'support', 'tickets'] });
    },
  });
}
