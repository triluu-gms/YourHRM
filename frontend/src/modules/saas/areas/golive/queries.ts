import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  goliveApi,
  type BatchRequest,
  type ColumnMappingRequest,
  type ComparisonNoteRequest,
  type ControlTotalRequest,
  type DecisionRequest,
  type NoteRequest,
  type PlanRequest,
  type SignRole,
} from './api';
import { opsApi, type JobFilter, type NewTicket, type ProvenanceQuery, type TenantSettings } from './opsApi';

const LONG = 10 * 60_000;

/** Go-live data hangs under `['saas', 'golive']`, tenant operations under `['saas', 'ops']`. */
export const goliveKeys = {
  all: ['saas', 'golive'] as const,
  plans: ['saas', 'golive', 'plans'] as const,
  plan: (id: UUID) => ['saas', 'golive', 'plan', id] as const,
  catalogue: (le?: UUID | null) => ['saas', 'golive', 'catalogue', le ?? null] as const,
  dashboard: (id: UUID) => ['saas', 'golive', 'plan', id, 'dashboard'] as const,
  totals: (id: UUID) => ['saas', 'golive', 'plan', id, 'totals'] as const,
  report: (id: UUID) => ['saas', 'golive', 'plan', id, 'report'] as const,
  runs: (id: UUID) => ['saas', 'golive', 'plan', id, 'runs'] as const,
  run: (id: UUID, runId: UUID) => ['saas', 'golive', 'plan', id, 'runs', runId] as const,
  adjustments: (id: UUID) => ['saas', 'golive', 'plan', id, 'adjustments'] as const,
  adjustment: (id: UUID, batchId: UUID) => ['saas', 'golive', 'plan', id, 'adjustments', batchId] as const,
  comparison: (id: UUID, runId: UUID) => ['saas', 'golive', 'plan', id, 'comparison', runId] as const,
  legalEntities: ['saas', 'golive', 'lookup', 'legal-entities'] as const,
  comparisonRuns: ['saas', 'golive', 'lookup', 'comparison-runs'] as const,
  importTypes: ['saas', 'golive', 'lookup', 'import-types'] as const,
  importJob: (jobId: UUID) => ['saas', 'golive', 'import-job', jobId] as const,
};

export const opsKeys = {
  settings: ['saas', 'ops', 'settings'] as const,
  jobs: (f: JobFilter) => ['saas', 'ops', 'jobs', f] as const,
  toggles: ['saas', 'ops', 'toggles'] as const,
  notices: ['saas', 'ops', 'notices'] as const,
  tickets: (openOnly: boolean) => ['saas', 'ops', 'tickets', openOnly] as const,
  ticket: (id: UUID) => ['saas', 'ops', 'ticket', id] as const,
  sender: ['saas', 'ops', 'sender'] as const,
  provenance: (q: ProvenanceQuery | null) => ['saas', 'ops', 'provenance', q] as const,
  keyHistory: (key: string) => ['saas', 'ops', 'key-history', key] as const,
  locations: ['saas', 'ops', 'locations'] as const,
};

// ------------------------------------------------------------------------------------------------ lookups

export const useLegalEntities = () => useQuery({ queryKey: goliveKeys.legalEntities, queryFn: goliveApi.legalEntities, staleTime: LONG });
export const useComparisonRuns = (enabled = true) =>
  useQuery({ queryKey: goliveKeys.comparisonRuns, queryFn: goliveApi.comparisonRuns, enabled });
export const useImportTypes = () => useQuery({ queryKey: goliveKeys.importTypes, queryFn: goliveApi.importTypes, staleTime: LONG });
export const useLocations = () => useQuery({ queryKey: opsKeys.locations, queryFn: opsApi.locations, staleTime: LONG });

// ------------------------------------------------------------------------------------------------ plans

export const usePlans = () => useQuery({ queryKey: goliveKeys.plans, queryFn: goliveApi.plans });
export const usePlan = (id: UUID) => useQuery({ queryKey: goliveKeys.plan(id), queryFn: () => goliveApi.plan(id) });
export const useCatalogue = (legalEntityId?: UUID | null) =>
  useQuery({ queryKey: goliveKeys.catalogue(legalEntityId), queryFn: () => goliveApi.catalogue(legalEntityId), placeholderData: keepPreviousData });
export const useDashboard = (id: UUID) => useQuery({ queryKey: goliveKeys.dashboard(id), queryFn: () => goliveApi.dashboard(id) });

/** Anything that changes a plan refreshes every view of it (dashboard, report, runs…). */
function useInvalidatePlan() {
  const qc = useQueryClient();
  return (id: UUID) =>
    Promise.all([
      qc.invalidateQueries({ queryKey: goliveKeys.plan(id) }),
      qc.invalidateQueries({ queryKey: goliveKeys.plans }),
    ]);
}

export function useCreatePlan() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: PlanRequest) => goliveApi.createPlan(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: goliveKeys.plans }),
  });
}

export function useUpdatePlan(id: UUID) {
  const invalidate = useInvalidatePlan();
  return useMutation({ mutationFn: (body: PlanRequest) => goliveApi.updatePlan(id, body), onSuccess: () => invalidate(id) });
}

// ------------------------------------------------------------------------------------------------ control totals / report

export const useControlTotals = (id: UUID) => useQuery({ queryKey: goliveKeys.totals(id), queryFn: () => goliveApi.controlTotals(id) });

export function usePutControlTotals(id: UUID) {
  const invalidate = useInvalidatePlan();
  return useMutation({ mutationFn: (totals: ControlTotalRequest[]) => goliveApi.putControlTotals(id, totals), onSuccess: () => invalidate(id) });
}

export const useReport = (id: UUID) => useQuery({ queryKey: goliveKeys.report(id), queryFn: () => goliveApi.report(id) });

export function useExplain(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: NoteRequest) => goliveApi.explain(id, body),
    onSuccess: (report) => {
      qc.setQueryData(goliveKeys.report(id), report);
      void qc.invalidateQueries({ queryKey: goliveKeys.dashboard(id) });
    },
  });
}

export const useRuns = (id: UUID) => useQuery({ queryKey: goliveKeys.runs(id), queryFn: () => goliveApi.runs(id) });
export const useRun = (id: UUID, runId: UUID | null) =>
  useQuery({ queryKey: goliveKeys.run(id, runId ?? ''), queryFn: () => goliveApi.run(id, runId as UUID), enabled: !!runId });

export function useFreeze(id: UUID) {
  const invalidate = useInvalidatePlan();
  return useMutation({ mutationFn: () => goliveApi.freeze(id), onSuccess: () => invalidate(id) });
}

export function useSign(id: UUID) {
  const invalidate = useInvalidatePlan();
  return useMutation({ mutationFn: (v: { runId: UUID; role: SignRole }) => goliveApi.sign(id, v.runId, v.role), onSuccess: () => invalidate(id) });
}

// ------------------------------------------------------------------------------------------------ adjustments

export const useAdjustments = (id: UUID) => useQuery({ queryKey: goliveKeys.adjustments(id), queryFn: () => goliveApi.adjustments(id) });
export const useAdjustment = (id: UUID, batchId: UUID | null) =>
  useQuery({ queryKey: goliveKeys.adjustment(id, batchId ?? ''), queryFn: () => goliveApi.adjustment(id, batchId as UUID), enabled: !!batchId });

export function useCreateAdjustment(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: BatchRequest) => goliveApi.createAdjustment(id, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: goliveKeys.adjustments(id) }),
  });
}

export function useSubmitAdjustment(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (batchId: UUID) => goliveApi.submitAdjustment(id, batchId),
    onSuccess: () => qc.invalidateQueries({ queryKey: goliveKeys.adjustments(id) }),
  });
}

export function useDecideAdjustment(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { batchId: UUID } & DecisionRequest) => goliveApi.decideAdjustment(id, v.batchId, { approve: v.approve, note: v.note }),
    onSuccess: () => qc.invalidateQueries({ queryKey: goliveKeys.adjustments(id) }),
  });
}

// ------------------------------------------------------------------------------------------------ comparison

export const useComparison = (id: UUID, runId: UUID | null) =>
  useQuery({ queryKey: goliveKeys.comparison(id, runId ?? ''), queryFn: () => goliveApi.comparison(id, runId as UUID), enabled: !!runId });

export function useComparisonNote(id: UUID, runId: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: ComparisonNoteRequest) => goliveApi.comparisonNote(id, runId, body),
    onSuccess: (v) => qc.setQueryData(goliveKeys.comparison(id, runId), v),
  });
}

// ------------------------------------------------------------------------------------------------ column mapping (Core)

export const useImportJob = (jobId: UUID | null) =>
  useQuery({ queryKey: goliveKeys.importJob(jobId ?? ''), queryFn: () => goliveApi.importJob(jobId as UUID), enabled: !!jobId });

export function useMapColumns(planId: UUID, jobId: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (mappings: ColumnMappingRequest[]) => goliveApi.mapColumns(jobId, mappings),
    onSuccess: (job) => {
      qc.setQueryData(goliveKeys.importJob(jobId), job);
      void qc.invalidateQueries({ queryKey: goliveKeys.plan(planId) });
    },
  });
}

// ------------------------------------------------------------------------------------------------ ops

export const useTenantSettings = () => useQuery({ queryKey: opsKeys.settings, queryFn: opsApi.settings });

export function useSaveTenantSettings() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { body: Omit<TenantSettings, 'version' | 'updatedAt' | 'updatedBy'>; version: number }) => opsApi.saveSettings(v.body, v.version),
    onSuccess: (s) => qc.setQueryData(opsKeys.settings, s),
  });
}

/** Polls every 10 s while a job is running or waiting. */
export const useTenantJobs = (f: JobFilter) =>
  useQuery({
    queryKey: opsKeys.jobs(f),
    queryFn: () => opsApi.jobs(f),
    placeholderData: keepPreviousData,
    refetchInterval: (q) => (q.state.data?.jobs.some((j) => j.state === 'RUNNING' || j.state === 'READY') ? 10_000 : false),
  });

export function useJobAction() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { id: UUID; action: 'retry' | 'cancel' }) => (v.action === 'retry' ? opsApi.retryJob(v.id) : opsApi.cancelJob(v.id)),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['saas', 'ops', 'jobs'] }),
  });
}

export const useToggles = () => useQuery({ queryKey: opsKeys.toggles, queryFn: opsApi.toggles });

export function useChooseToggle() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { key: string; optIn: boolean }) => opsApi.chooseToggle(v.key, v.optIn),
    onSuccess: (t) => qc.setQueryData(opsKeys.toggles, t),
  });
}

export const useNotices = () => useQuery({ queryKey: opsKeys.notices, queryFn: opsApi.notices, staleTime: 5 * 60_000 });

export const useTickets = (openOnly: boolean) => useQuery({ queryKey: opsKeys.tickets(openOnly), queryFn: () => opsApi.tickets(openOnly) });
export const useTicket = (id: UUID) => useQuery({ queryKey: opsKeys.ticket(id), queryFn: () => opsApi.ticket(id) });

export function useOpenTicket() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: NewTicket) => opsApi.openTicket(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: ['saas', 'ops', 'tickets'] }),
  });
}

export function useCommentTicket(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: string) => opsApi.comment(id, body),
    onSuccess: (v) => {
      qc.setQueryData(opsKeys.ticket(id), v);
      void qc.invalidateQueries({ queryKey: ['saas', 'ops', 'tickets'] });
    },
  });
}

export const useSender = () => useQuery({ queryKey: opsKeys.sender, queryFn: opsApi.sender });

export function useSaveSender() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { displayName: string; replyTo?: string | null }) => opsApi.saveSender(v.displayName, v.replyTo),
    onSuccess: (s) => qc.setQueryData(opsKeys.sender, s),
  });
}

export const useProvenance = (q: ProvenanceQuery | null) =>
  useQuery({ queryKey: opsKeys.provenance(q), queryFn: () => opsApi.provenance(q as ProvenanceQuery), enabled: !!q });

export const useKeyHistory = (key: string | null) =>
  useQuery({ queryKey: opsKeys.keyHistory(key ?? ''), queryFn: () => opsApi.keyHistory(key as string), enabled: !!key });
