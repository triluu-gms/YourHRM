import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { templatesApi, type TemplateDraft, type TemplateRow } from './api';

export const templateKeys = {
  all: ['platform', 'statutory-templates'] as const,
  list: (formCode?: string) => ['platform', 'statutory-templates', 'list', formCode ?? ''] as const,
  one: (id: UUID) => ['platform', 'statutory-templates', 'one', id] as const,
};

export const useTemplates = (formCode?: string) =>
  useQuery({ queryKey: templateKeys.list(formCode), queryFn: () => templatesApi.list(formCode || undefined) });
export const useTemplate = (id: UUID) => useQuery({ queryKey: templateKeys.one(id), queryFn: () => templatesApi.get(id) });

function useTemplateMutation<A>(fn: (a: A) => Promise<TemplateRow>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (row) => {
      qc.setQueryData(templateKeys.one(row.id), row);
      void qc.invalidateQueries({ queryKey: ['platform', 'statutory-templates', 'list'] });
    },
  });
}

export const useCreateTemplate = () => useTemplateMutation((d: TemplateDraft) => templatesApi.create(d));
export const useUpdateTemplate = (id: UUID) => useTemplateMutation((d: TemplateDraft) => templatesApi.update(id, d));
export const useApproveTemplate = (id: UUID) => useTemplateMutation(() => templatesApi.approve(id));
export const useReturnTemplate = (id: UUID) => useTemplateMutation(() => templatesApi.returnToDraft(id));
export const useWithdrawTemplate = (id: UUID) => useTemplateMutation(() => templatesApi.withdraw(id));

export function usePublishTemplate(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => templatesApi.publish(id),
    onSuccess: (r) => {
      qc.setQueryData(templateKeys.one(id), r.template);
      void qc.invalidateQueries({ queryKey: templateKeys.all });
    },
  });
}

export function useDeleteTemplate() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: UUID) => templatesApi.delete(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: templateKeys.all }),
  });
}
