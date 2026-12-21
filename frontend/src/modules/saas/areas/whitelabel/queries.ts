import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { whiteLabelApi, type WhiteLabelSettings } from './api';

export const whiteLabelKeys = {
  branding: ['saas', 'branding'] as const,
  settings: ['saas', 'white-label'] as const,
};

/** The branding every user sees; cached for the session (a change by the admin refreshes it). */
export const useBranding = () =>
  useQuery({ queryKey: whiteLabelKeys.branding, queryFn: whiteLabelApi.branding, staleTime: 5 * 60_000, retry: false });

export const useWhiteLabelSettings = () => useQuery({ queryKey: whiteLabelKeys.settings, queryFn: whiteLabelApi.settings });

/** Every change answers the new settings; the branding of the shell is reloaded too. */
export function useWhiteLabelChange<V>(fn: (v: V) => Promise<WhiteLabelSettings>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (settings) => {
      qc.setQueryData(whiteLabelKeys.settings, settings);
      void qc.invalidateQueries({ queryKey: whiteLabelKeys.branding });
    },
  });
}
