import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  applicationsApi,
  assignedApi,
  candidatesApi,
  pipelineApi,
  reportsApi,
  talentPoolsApi,
  type ApplicationQuery,
  type CandidateSearch,
  type ReasonKind,
  type ReportFilter,
} from './api';

/** Everything of this area hangs under `['rec', 'candidates']` so one invalidation refreshes every view. */
export const recKeys = {
  all: ['rec', 'candidates'] as const,
  search: (q: CandidateSearch) => ['rec', 'candidates', 'search', q] as const,
  candidate: (id: UUID) => ['rec', 'candidates', 'candidate', id] as const,
  sub: (id: UUID, what: string) => ['rec', 'candidates', 'candidate', id, what] as const,
  applications: (q: ApplicationQuery) => ['rec', 'candidates', 'applications', q] as const,
  assigned: (q: object) => ['rec', 'candidates', 'assigned', q] as const,
  assignedHistory: (id: UUID) => ['rec', 'candidates', 'assigned-history', id] as const,
  parsed: (fileId: UUID) => ['rec', 'candidates', 'parsed', fileId] as const,
  history: (id: UUID) => ['rec', 'candidates', 'history', id] as const,
  pipeline: (openingId: UUID) => ['rec', 'candidates', 'pipeline', openingId] as const,
  templates: ['rec', 'candidates', 'templates'] as const,
  reasons: (kind: ReasonKind) => ['rec', 'candidates', 'reasons', kind] as const,
  messageTemplates: ['rec', 'candidates', 'message-templates'] as const,
  pools: ['rec', 'candidates', 'pools'] as const,
  members: (id: UUID, lapsed: boolean) => ['rec', 'candidates', 'pools', id, lapsed] as const,
  report: (name: string, f: ReportFilter) => ['rec', 'candidates', 'report', name, f] as const,
};

/** A mutation that refreshes the whole area on success. */
export function useRecMutation<A, R>(fn: (args: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: recKeys.all }) });
}

export const useCandidateSearch = (q: CandidateSearch) =>
  useQuery({ queryKey: recKeys.search(q), queryFn: () => candidatesApi.search(q) });
export const useCandidate = (id: UUID) => useQuery({ queryKey: recKeys.candidate(id), queryFn: () => candidatesApi.get(id) });
/** Re-reads the list every 10 s while a file is still being antivirus-scanned (D-rec-r2-dev4-06). */
export const useCandidateFiles = (id: UUID) =>
  useQuery({
    queryKey: recKeys.sub(id, 'files'),
    queryFn: () => candidatesApi.files(id),
    refetchInterval: (q) => (q.state.data?.some((f) => f.scanStatus === 'PENDING') ? 10_000 : false),
  });
export const useCandidateTimeline = (id: UUID) =>
  useQuery({ queryKey: recKeys.sub(id, 'timeline'), queryFn: () => candidatesApi.timeline(id) });
export const useCandidateDuplicates = (id: UUID) =>
  useQuery({ queryKey: recKeys.sub(id, 'duplicates'), queryFn: () => candidatesApi.duplicates(id) });
export const useCandidateMerges = (id: UUID) =>
  useQuery({ queryKey: recKeys.sub(id, 'merges'), queryFn: () => candidatesApi.merges(id) });

export const useApplications = (q: ApplicationQuery, enabled = true) =>
  useQuery({ queryKey: recKeys.applications(q), queryFn: () => applicationsApi.list(q), enabled });
export const useApplicationHistory = (id: UUID | undefined) =>
  useQuery({ queryKey: recKeys.history(id ?? ''), queryFn: () => applicationsApi.history(id as UUID), enabled: !!id });
export const useOpeningPipeline = (openingId: UUID) =>
  useQuery({ queryKey: recKeys.pipeline(openingId), queryFn: () => pipelineApi.openingPipeline(openingId) });

export const usePipelineTemplates = () => useQuery({ queryKey: recKeys.templates, queryFn: pipelineApi.templates });
export const useReasonCodes = (kind: ReasonKind) =>
  useQuery({ queryKey: recKeys.reasons(kind), queryFn: () => pipelineApi.reasons(kind) });
export const useMessageTemplates = (enabled = true) =>
  useQuery({ queryKey: recKeys.messageTemplates, queryFn: pipelineApi.messageTemplates, enabled });

export const useTalentPools = () => useQuery({ queryKey: recKeys.pools, queryFn: talentPoolsApi.list });
export const usePoolMembers = (id: UUID | undefined, includeLapsed: boolean) =>
  useQuery({
    queryKey: recKeys.members(id ?? '', includeLapsed),
    queryFn: () => talentPoolsApi.members(id as UUID, includeLapsed),
    enabled: !!id,
  });

export const useFunnel = (f: ReportFilter) => useQuery({ queryKey: recKeys.report('funnel', f), queryFn: () => reportsApi.funnel(f) });
export const useTimeToFill = (f: ReportFilter) =>
  useQuery({ queryKey: recKeys.report('ttf', f), queryFn: () => reportsApi.timeToFill(f) });
export const useRejections = (f: ReportFilter) =>
  useQuery({ queryKey: recKeys.report('rejections', f), queryFn: () => reportsApi.rejections(f) });

export const useAssignedApplications = (q: { openingId?: UUID; status?: string; limit?: number; offset?: number }) =>
  useQuery({ queryKey: recKeys.assigned(q), queryFn: () => assignedApi.list(q) });
export const useAssignedHistory = (id: UUID | undefined) =>
  useQuery({ queryKey: recKeys.assignedHistory(id ?? ''), queryFn: () => assignedApi.history(id as UUID), enabled: !!id });
/** Fetched only when the recruiter opens the review (the read is audited). */
export const useParseProposal = (candidateId: UUID, fileId: UUID | undefined) =>
  useQuery({
    queryKey: recKeys.parsed(fileId ?? ''),
    queryFn: () => candidatesApi.parsed(candidateId, fileId as UUID),
    enabled: !!fileId,
    staleTime: 0,
  });
