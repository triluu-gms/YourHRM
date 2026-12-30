import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { pwaApi } from './api';

/** The user's devices are listed by the messaging preferences page under this key. */
const DEVICES = ['saas', 'integration', 'messaging-me'] as const;

export const useWebPushConfig = () => useQuery({ queryKey: ['saas', 'pwa', 'web-push'], queryFn: pwaApi.webPush, staleTime: 5 * 60_000 });

export function useRegisterWebDevice() {
  const qc = useQueryClient();
  return useMutation({ mutationFn: pwaApi.registerWebDevice, onSuccess: () => qc.invalidateQueries({ queryKey: DEVICES }) });
}

export function useRemoveWebDevice() {
  const qc = useQueryClient();
  return useMutation({ mutationFn: (id: UUID) => pwaApi.removeDevice(id), onSuccess: () => qc.invalidateQueries({ queryKey: DEVICES }) });
}
