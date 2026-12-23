import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { appraisalApi, type CycleInput, type CyclePhase } from './api';

export const appraisalKeys = {
  all: ['people', 'appraisal'] as const,
  cycles: ['people', 'appraisal', 'cycles'] as const,
  templates: ['people', 'appraisal', 'templates'] as const,
  mine: ['people', 'appraisal', 'mine'] as const,
};

export const useCycles = () => useQuery({ queryKey: appraisalKeys.cycles, queryFn: appraisalApi.cycles });
export const useTemplates = () => useQuery({ queryKey: appraisalKeys.templates, queryFn: appraisalApi.templates });
export const useMyAppraisals = () => useQuery({ queryKey: appraisalKeys.mine, queryFn: appraisalApi.myAppraisals });

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: appraisalKeys.all });
}

export function useCreateCycle() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (body: CycleInput) => appraisalApi.createCycle(body), onSuccess: done });
}

export function useLaunchCycle() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; version: number }) => appraisalApi.launch(v.id, v.version), onSuccess: done });
}

export function useAdvanceCycle() {
  const done = useInvalidate();
  return useMutation({
    mutationFn: (v: { id: UUID; phase: CyclePhase; version: number }) => appraisalApi.advance(v.id, v.phase, v.version),
    onSuccess: done,
  });
}

export function useAcknowledge() {
  const done = useInvalidate();
  return useMutation({ mutationFn: (v: { id: UUID; comment?: string }) => appraisalApi.acknowledge(v.id, v.comment), onSuccess: done });
}
