import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import { checkInApi, connectorsApi, geofencesApi, type CheckInQuery, type ConnectorRequest, type GeofenceRequest } from './api';

/** Everything of this area hangs under `['att', 'capture']`; a decided check-in also refreshes timesheets. */
export const captureKeys = {
  all: ['att', 'capture'] as const,
  connectors: () => ['att', 'capture', 'connectors'] as const,
  geofences: (le?: UUID) => ['att', 'capture', 'geofences', le ?? null] as const,
  options: () => ['att', 'capture', 'me'] as const,
  checkIns: (q: CheckInQuery) => ['att', 'capture', 'check-ins', q] as const,
};

function useInvalidate(alsoTimesheets = false) {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: captureKeys.all });
    if (alsoTimesheets) void qc.invalidateQueries({ queryKey: ['att', 'timesheets'] });
  };
}

export const useConnectors = () => useQuery({ queryKey: captureKeys.connectors(), queryFn: connectorsApi.list });

export function useConfigureConnector() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ deviceId, body }: { deviceId: UUID; body: ConnectorRequest }) => connectorsApi.configure(deviceId, body),
    onSuccess: invalidate,
  });
}

export const useGeofences = (le?: UUID) => useQuery({ queryKey: captureKeys.geofences(le), queryFn: () => geofencesApi.list(le) });

export function useSaveGeofence() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, body }: { id?: UUID; body: GeofenceRequest }) => (id ? geofencesApi.update(id, body) : geofencesApi.create(body)),
    onSuccess: invalidate,
  });
}

export const useCheckInOptions = () => useQuery({ queryKey: captureKeys.options(), queryFn: checkInApi.options, retry: false });

export function useWebCheckIn() {
  const invalidate = useInvalidate(true);
  return useMutation({
    mutationFn: ({ clientRef, direction }: { clientRef: string; direction: 'IN' | 'OUT' }) => checkInApi.web(clientRef, direction),
    onSuccess: invalidate,
  });
}

export const useCheckIns = (q: CheckInQuery) =>
  useQuery({ queryKey: captureKeys.checkIns(q), queryFn: () => checkInApi.list(q), placeholderData: keepPreviousData });

export function useDecideCheckIn() {
  const invalidate = useInvalidate(true);
  return useMutation({
    mutationFn: ({ id, approve, note }: { id: UUID; approve: boolean; note?: string }) => checkInApi.decide(id, approve, note),
    onSuccess: invalidate,
  });
}
