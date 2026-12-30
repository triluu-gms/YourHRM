import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { privacyApi, type IncidentView, type PolicyRequest, type ReportIncident } from './api';

export const privacyKeys = {
  incidents: ['platform', 'privacy', 'incidents'] as const,
  incident: (id: UUID) => ['platform', 'privacy', 'incident', id] as const,
  templates: (id: UUID) => ['platform', 'privacy', 'incident', id, 'templates'] as const,
  retention: ['platform', 'privacy', 'retention'] as const,
};

export const useIncidents = () => useQuery({ queryKey: privacyKeys.incidents, queryFn: privacyApi.incidents, refetchInterval: 60_000 });
export const useIncident = (id: UUID) => useQuery({ queryKey: privacyKeys.incident(id), queryFn: () => privacyApi.incident(id), refetchInterval: 60_000 });
export const useNoticeTemplates = (id: UUID, enabled: boolean) =>
  useQuery({ queryKey: privacyKeys.templates(id), queryFn: () => privacyApi.templates(id), enabled });

export function useReportIncident() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: ReportIncident) => privacyApi.report(body),
    onSuccess: (v) => {
      qc.setQueryData(privacyKeys.incident(v.incident.id), v);
      void qc.invalidateQueries({ queryKey: privacyKeys.incidents });
    },
  });
}

/** Every incident mutation returns the incident view. */
export function useIncidentMutation<A>(id: UUID, fn: (a: A) => Promise<IncidentView>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (v) => {
      qc.setQueryData(privacyKeys.incident(id), v);
      void qc.invalidateQueries({ queryKey: privacyKeys.incidents });
      void qc.invalidateQueries({ queryKey: privacyKeys.templates(id) });
    },
  });
}

export const useRetentionPolicies = () => useQuery({ queryKey: privacyKeys.retention, queryFn: privacyApi.retention });

export function usePutRetention() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ category, body }: { category: string; body: PolicyRequest }) => privacyApi.putRetention(category, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.retention }),
  });
}

/** BR-SAAS-082: switch a category between counting and applying (PO + DPO decision as the reason). */
export function usePutRetentionApply() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ category, enabled, reason }: { category: string; enabled: boolean; reason: string }) => privacyApi.putRetentionApply(category, enabled, reason),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.retention }),
  });
}
