import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { http, type ISODate, type UUID } from '@/shared/api';
import { filesApi, type ExportRequest, type OutputFileFilters, type ParameterValues, type ReportKind, type ScheduleRequest, type UploadMark } from './api';

/** EP-SAAS-07 data hangs under `['saas', 'files']`. */
export const filesKeys = {
  all: ['saas', 'files'] as const,
  catalogue: (module?: string) => ['saas', 'files', 'catalogue', module ?? ''] as const,
  form: (code: string) => ['saas', 'files', 'form', code] as const,
  templates: (formCode?: string) => ['saas', 'files', 'templates', formCode ?? ''] as const,
  inForce: (formCode: string, period: ISODate) => ['saas', 'files', 'in-force', formCode, period] as const,
  kinds: () => ['saas', 'files', 'kinds'] as const,
  outputs: (f?: OutputFileFilters) => (f ? (['saas', 'files', 'outputs', f] as const) : (['saas', 'files', 'outputs'] as const)),
  legalEntities: () => ['saas', 'files', 'legal-entities'] as const,
  exports: () => ['saas', 'files', 'report-exports'] as const,
  schedules: () => ['saas', 'files', 'report-schedules'] as const,
};

export const useCatalogue = (module?: string) =>
  useQuery({ queryKey: filesKeys.catalogue(module), queryFn: () => filesApi.catalogue(module), placeholderData: keepPreviousData });

export const useReportForm = (code: string) => useQuery({ queryKey: filesKeys.form(code), queryFn: () => filesApi.form(code) });

export const usePreview = (code: string) =>
  useMutation({ mutationFn: ({ parameters, limit }: { parameters: ParameterValues; limit?: number }) => filesApi.preview(code, parameters, limit) });

export const useExportReport = (code: string) => useMutation({ mutationFn: (body: ExportRequest) => filesApi.exportReport(code, body) });

export const useTemplates = (formCode?: string) =>
  useQuery({ queryKey: filesKeys.templates(formCode), queryFn: () => filesApi.templates(formCode) });

export const useInForce = (formCode: string | undefined, period: ISODate | undefined) =>
  useQuery({
    queryKey: filesKeys.inForce(formCode ?? '', period ?? ''),
    queryFn: () => filesApi.inForce(formCode as string, period as ISODate),
    enabled: !!formCode && !!period,
  });

export const useValidateXml = () =>
  useMutation({ mutationFn: ({ formCode, period, file }: { formCode: string; period: ISODate; file: Blob }) => filesApi.validate(formCode, period, file) });

export const useOutputKinds = () => useQuery({ queryKey: filesKeys.kinds(), queryFn: filesApi.kinds, staleTime: 10 * 60_000 });

export const useOutputFiles = (filters: OutputFileFilters) =>
  useQuery({ queryKey: filesKeys.outputs(filters), queryFn: () => filesApi.files(filters), placeholderData: keepPreviousData });

export function useDownloadOutput() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ kind, id, fallback }: { kind: string; id: UUID; fallback: string }) => filesApi.download(kind, id, fallback),
    // the download count, last download and history changed
    onSettled: () => qc.invalidateQueries({ queryKey: filesKeys.outputs() }),
  });
}

export function useMarkUploaded() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ kind, id, body }: { kind: string; id: UUID; body: UploadMark }) => filesApi.markUploaded(kind, id, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: filesKeys.outputs() }),
  });
}

/** Legal entities for the filters and the file list (Core's list endpoint; the area may not import Core's code). */
export interface LegalEntityOption {
  id: UUID;
  code: string;
  current?: { legalNameVi?: string | null; legalNameEn?: string | null; shortName?: string | null } | null;
}

export const useLegalEntities = () =>
  useQuery({
    queryKey: filesKeys.legalEntities(),
    queryFn: () => http.get<LegalEntityOption[]>('/core/legal-entities'),
    staleTime: 10 * 60_000,
  });

// ------------------------------------------------------------------------- background exports / schedules (053 / 048)

/** "My exports": polls while one is queued or running. */
export const useMyExports = () =>
  useQuery({
    queryKey: filesKeys.exports(),
    queryFn: filesApi.myExports,
    refetchInterval: (q) => (q.state.data?.some((e) => e.status === 'QUEUED' || e.status === 'RUNNING') ? 5_000 : false),
  });

export function useQueueExport(code: string, kind: ReportKind) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: ExportRequest) => filesApi.queueExport(code, kind, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: filesKeys.exports() }),
  });
}

export function useExportLink() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: UUID) => filesApi.exportLink(id),
    onSettled: () => qc.invalidateQueries({ queryKey: filesKeys.exports() }),
  });
}

export const useSchedules = () => useQuery({ queryKey: filesKeys.schedules(), queryFn: filesApi.schedules });

function useScheduleMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: filesKeys.schedules() });
      void qc.invalidateQueries({ queryKey: filesKeys.exports() });
    },
  });
}

export const useCreateSchedule = () => useScheduleMutation((body: ScheduleRequest) => filesApi.createSchedule(body));
export const useUpdateSchedule = () =>
  useScheduleMutation(({ id, body }: { id: UUID; body: ScheduleRequest }) => filesApi.updateSchedule(id, body));
export const useSetScheduleActive = () =>
  useScheduleMutation(({ id, active }: { id: UUID; active: boolean }) => filesApi.setScheduleActive(id, active));
export const useRunSchedule = () => useScheduleMutation((id: UUID) => filesApi.runSchedule(id));
