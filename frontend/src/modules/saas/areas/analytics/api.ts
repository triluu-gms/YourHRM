import { http, type ISOInstant, type UUID } from '@/shared/api';

/* Analytics slice (Phase 2, dev4): report designer (BR-SAAS-049), role dashboards (050), HR analytics (051). */

export const AGGREGATES = ['COUNT', 'SUM', 'AVG', 'MIN', 'MAX'] as const;
export const OPERATORS = ['EQ', 'NE', 'CONTAINS', 'GT', 'GE', 'LT', 'LE', 'EMPTY', 'NOT_EMPTY'] as const;
export const VISUALIZATIONS = ['TABLE', 'PIVOT', 'BAR', 'LINE', 'PIE'] as const;
export type Visualization = (typeof VISUALIZATIONS)[number];

export interface Measure {
  column?: string | null;
  aggregate: (typeof AGGREGATES)[number];
}
export interface Filter {
  column: string;
  operator: (typeof OPERATORS)[number];
  value?: string | null;
}
/** `Aggregation.Spec`: a closed list, never SQL. */
export interface Spec {
  dimensions: string[];
  measures: Measure[];
  filters: Filter[];
  sortBy?: string | null;
  descending?: boolean;
  limit?: number;
}

export interface DatasetSummary {
  code: string;
  module: string;
  nameVi: string;
  nameEn: string;
}
export interface DatasetColumn {
  key: string;
  labelVi: string;
  labelEn: string;
  type: string;
  sensitivity: 'NONE' | 'PII' | 'PAY';
}
export interface DatasetForm {
  report: DatasetSummary;
  columns: DatasetColumn[];
}

export interface Rendered {
  columns: string[];
  rows: unknown[][];
  truncated: boolean;
  datasetTruncated: boolean;
  maskLevel: string;
  computedAt: ISOInstant;
}

export interface DesignRequest {
  name: string;
  description?: string | null;
  datasetCode: string;
  parameters?: Record<string, unknown>;
  visualization: Visualization;
  spec: Spec;
  visibility: 'PRIVATE' | 'TENANT';
}
export interface DesignView extends DesignRequest {
  id: UUID;
  mine: boolean;
  updatedAt: ISOInstant;
}

export interface Widget {
  designId: UUID;
  title?: string | null;
  width?: number;
}
export interface DashboardView {
  id: UUID;
  name: string;
  audienceRoles: string[];
  audiencePermissions: string[];
  widgets: Widget[];
  mine: boolean;
  updatedAt: ISOInstant;
}
export interface RenderedWidget {
  widget: Widget;
  designName?: string | null;
  visualization?: Visualization | null;
  result?: Rendered | null;
  error?: string | null;
}

/** A Core role the dashboard can be shared with (D-dev4-16 (c)). */
export interface RoleOption {
  code: string;
  nameVi: string;
  nameEn: string;
}
export interface DashboardRequest {
  name: string;
  audienceRoles: string[];
  audiencePermissions: string[];
  widgets: Widget[];
}

export interface MonthMetrics {
  month: string;
  headcount: number;
  hires: number;
  leavers: number;
  turnoverPercent: number;
}
export interface HrMetricsView {
  from: string;
  to: string;
  months: MonthMetrics[];
  truncated: boolean;
}

export const analyticsApi = {
  datasets: () => http.get<{ module: string; reports: DatasetSummary[] }[]>('/saas/analytics/datasets'),
  dataset: (code: string) => http.get<DatasetForm>(`/saas/analytics/datasets/${code}`),
  preview: (datasetCode: string, spec: Spec) => http.post<Rendered>('/saas/analytics/designs/preview', { datasetCode, spec }),
  designs: () => http.get<DesignView[]>('/saas/analytics/designs'),
  createDesign: (body: DesignRequest) => http.post<DesignView>('/saas/analytics/designs', body),
  deleteDesign: (id: UUID) => http.delete<void>(`/saas/analytics/designs/${id}`),
  runDesign: (id: UUID) => http.post<Rendered>(`/saas/analytics/designs/${id}/run`),
  dashboards: () => http.get<DashboardView[]>('/saas/analytics/dashboards'),
  createDashboard: (body: DashboardRequest) => http.post<DashboardView>('/saas/analytics/dashboards', body),
  audienceRoles: () => http.get<RoleOption[]>('/saas/analytics/dashboards/audience-roles'),
  renderDashboard: (id: UUID) => http.get<RenderedWidget[]>(`/saas/analytics/dashboards/${id}/render`),
  hrMetrics: (from?: string, to?: string) => http.get<HrMetricsView>('/saas/analytics/hr-metrics', { params: { from, to } }),
};
