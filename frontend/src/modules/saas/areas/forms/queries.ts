import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { formLayoutKey } from '@/shared/components';
import { formLayoutApi, type FormView } from './api';

export const formKeys = {
  forms: ['saas', 'form-layouts'] as const,
  form: (key: string) => ['saas', 'form-layouts', key] as const,
};

export const useForms = () => useQuery({ queryKey: formKeys.forms, queryFn: formLayoutApi.forms });
export const useFormLayoutVersions = (key?: string) =>
  useQuery({ queryKey: formKeys.form(key ?? ''), queryFn: () => formLayoutApi.form(key as string), enabled: !!key });

/** Every change answers the form's versions; the list and the layout forms apply are refreshed. */
export function useFormChange<V>(key: string, fn: (v: V) => Promise<FormView>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (view) => {
      qc.setQueryData(formKeys.form(key), view);
      void qc.invalidateQueries({ queryKey: formKeys.forms, exact: true });
      void qc.invalidateQueries({ queryKey: formLayoutKey(key) });
    },
  });
}
