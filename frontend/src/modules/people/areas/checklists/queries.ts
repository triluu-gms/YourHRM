import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  checklistApi,
  checklistTemplateApi,
  type ChecklistEvent,
  type ChecklistTemplateRequest,
  type NewTaskRequest,
  type OpenChecklistRequest,
} from './api';

/** `['people','checklists']` is also the prefix of the dashboard's own keys, so one invalidation refreshes both. */
export const checklistKeys = {
  all: ['people', 'checklists'] as const,
  templates: ['people', 'checklists', 'templates'] as const,
  templateList: (eventType?: ChecklistEvent) => ['people', 'checklists', 'templates', 'list', eventType ?? null] as const,
  template: (id: UUID) => ['people', 'checklists', 'templates', 'detail', id] as const,
  employment: (employmentId: UUID) => ['people', 'checklists', 'employment', employmentId] as const,
};

export function useChecklistTemplates(eventType?: ChecklistEvent, enabled = true) {
  return useQuery({
    queryKey: checklistKeys.templateList(eventType),
    queryFn: () => checklistTemplateApi.list(eventType),
    enabled,
  });
}

export function useChecklistTemplate(id: UUID | null) {
  return useQuery({
    queryKey: checklistKeys.template(id ?? ''),
    queryFn: () => checklistTemplateApi.get(id as UUID),
    enabled: !!id,
  });
}

export function useSaveChecklistTemplate(id: UUID | null) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: ChecklistTemplateRequest) => (id ? checklistTemplateApi.update(id, body) : checklistTemplateApi.create(body)),
    onSuccess: () => void qc.invalidateQueries({ queryKey: checklistKeys.templates }),
  });
}

export function useEmploymentChecklists(employmentId: UUID | null | undefined) {
  return useQuery({
    queryKey: checklistKeys.employment(employmentId ?? ''),
    queryFn: () => checklistApi.forEmployment(employmentId as UUID),
    enabled: !!employmentId,
  });
}

export function useOpenChecklist() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ employmentId, body }: { employmentId: UUID; body: OpenChecklistRequest }) => checklistApi.open(employmentId, body),
    onSuccess: () => void qc.invalidateQueries({ queryKey: checklistKeys.all }),
  });
}

export function useAddChecklistTask(checklistId: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: NewTaskRequest) => checklistApi.addTask(checklistId, body),
    onSuccess: () => void qc.invalidateQueries({ queryKey: checklistKeys.all }),
  });
}
