import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { bankFilesApi, type GenerateBody, type TemplateBody } from './api';

/** Bank templates and files hang under `['pay', 'bank-files']`. */
export const bankKeys = {
  all: ['pay', 'bank-files'] as const,
  templates: (p: unknown) => ['pay', 'bank-files', 'templates', p] as const,
  files: (runId: UUID) => ['pay', 'bank-files', 'run', runId] as const,
  file: (id: UUID) => ['pay', 'bank-files', 'file', id] as const,
};

export const useBankTemplates = (params: { bankCode?: string; status?: string } = {}) =>
  useQuery({ queryKey: bankKeys.templates(params), queryFn: () => bankFilesApi.templates(params) });
export const useBankFiles = (runId: UUID | undefined) =>
  useQuery({ queryKey: bankKeys.files(runId ?? ''), queryFn: () => bankFilesApi.files(runId as UUID), enabled: !!runId });
export const useBankFile = (id: UUID | null) =>
  useQuery({ queryKey: bankKeys.file(id ?? ''), queryFn: () => bankFilesApi.file(id as UUID), enabled: !!id });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: bankKeys.all }) });
}

export const useSaveTemplate = () =>
  useInvalidating((a: { baseId?: UUID; body: TemplateBody }) =>
    a.baseId ? bankFilesApi.newVersion(a.baseId, a.body) : bankFilesApi.createTemplate(a.body),
  );
export const useTemplateStatus = () =>
  useInvalidating((a: { id: UUID; status: 'ACTIVE' | 'INACTIVE'; version: number }) => bankFilesApi.setStatus(a.id, a.status, a.version));
export const usePreviewTemplate = () => useMutation({ mutationFn: bankFilesApi.preview });
export const useGenerateBankFiles = () => useInvalidating((a: { runId: UUID; body: GenerateBody }) => bankFilesApi.generate(a.runId, a.body));
export const useMarkSent = () => useInvalidating((a: { id: UUID; version: number }) => bankFilesApi.markSent(a.id, a.version));
