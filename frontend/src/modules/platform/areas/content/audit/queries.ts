import { useMutation, useQuery } from '@tanstack/react-query';
import { auditApi, type AccessFilter, type EventFilter } from './api';

export const usePlatformEvents = (f: EventFilter) => useQuery({ queryKey: ['platform', 'audit', 'events', f], queryFn: () => auditApi.events(f) });
export const useOperatorAccess = (f: AccessFilter) =>
  useQuery({ queryKey: ['platform', 'audit', 'operator-access', f], queryFn: () => auditApi.operatorAccess(f) });
/** Verification re-computes the whole chain: run on demand. */
export const useVerifyChain = () => useMutation({ mutationFn: auditApi.verify });
