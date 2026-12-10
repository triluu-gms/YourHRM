import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { supportApi, type BreakGlass, type GrantRequest, type StatusChange } from './api';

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
