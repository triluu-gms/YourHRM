import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { analyticsApi, type DashboardRequest, type DesignRequest } from './api';

export const analyticsKeys = {
  datasets: ['saas', 'analytics', 'datasets'] as const,
  dataset: (code: string) => ['saas', 'analytics', 'dataset', code] as const,
  designs: ['saas', 'analytics', 'designs'] as const,
  dashboards: ['saas', 'analytics', 'dashboards'] as const,
  audienceRoles: ['saas', 'analytics', 'audience-roles'] as const,
  render: (id: UUID) => ['saas', 'analytics', 'dashboards', id, 'render'] as const,
  metrics: (from?: string, to?: string) => ['saas', 'analytics', 'metrics', from ?? null, to ?? null] as const,
};

export const useDatasets = (enabled = true) => useQuery({ queryKey: analyticsKeys.datasets, queryFn: analyticsApi.datasets, enabled });
export const useDataset = (code?: string) =>
  useQuery({ queryKey: analyticsKeys.dataset(code ?? ''), queryFn: () => analyticsApi.dataset(code as string), enabled: !!code });
export const useDesigns = (enabled = true) => useQuery({ queryKey: analyticsKeys.designs, queryFn: analyticsApi.designs, enabled });
export const useDashboards = (enabled = true) => useQuery({ queryKey: analyticsKeys.dashboards, queryFn: analyticsApi.dashboards, enabled });
export const useAudienceRoles = (enabled = true) =>
  useQuery({ queryKey: analyticsKeys.audienceRoles, queryFn: analyticsApi.audienceRoles, enabled });
export const useRenderDashboard = (id?: UUID) =>
  useQuery({ queryKey: analyticsKeys.render(id ?? ''), queryFn: () => analyticsApi.renderDashboard(id as UUID), enabled: !!id });
export const useHrMetrics = (from?: string, to?: string, enabled = true) =>
  useQuery({ queryKey: analyticsKeys.metrics(from, to), queryFn: () => analyticsApi.hrMetrics(from, to), enabled });

export function useCreateDesign() {
  const qc = useQueryClient();
  return useMutation({ mutationFn: (v: DesignRequest) => analyticsApi.createDesign(v), onSuccess: () => qc.invalidateQueries({ queryKey: analyticsKeys.designs }) });
}
export function useDeleteDesign() {
  const qc = useQueryClient();
  return useMutation({ mutationFn: (id: UUID) => analyticsApi.deleteDesign(id), onSuccess: () => qc.invalidateQueries({ queryKey: analyticsKeys.designs }) });
}
export function useCreateDashboard() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: DashboardRequest) => analyticsApi.createDashboard(v),
    onSuccess: () => qc.invalidateQueries({ queryKey: analyticsKeys.dashboards }),
  });
}
