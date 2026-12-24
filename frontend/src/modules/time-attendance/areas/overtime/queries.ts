import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { overtimeApi, type CompChoice, type ConsentMethod, type CreateOvertimeRequest, type RangeParams } from './api';

/** Everything of this area hangs under `['att', 'overtime']` so one invalidation refreshes every view. */
export const overtimeKeys = {
  all: ['att', 'overtime'] as const,
  request: (id: UUID) => ['att', 'overtime', 'request', id] as const,
  requests: (employmentId: UUID, p: RangeParams) => ['att', 'overtime', 'requests', employmentId, p] as const,
  results: (employmentId: UUID, p: RangeParams) => ['att', 'overtime', 'results', employmentId, p] as const,
  caps: (employmentId: UUID, date: ISODate) => ['att', 'overtime', 'caps', employmentId, date] as const,
  regime: (legalEntityId: UUID, date: ISODate) => ['att', 'overtime', 'regime', legalEntityId, date] as const,
  detections: (employmentId: UUID, p: RangeParams) => ['att', 'overtime', 'detections', employmentId, p] as const,
  // Dev3 ta-p2-r2 (D-ta-dev3-05)
  capWarnings: (employmentId: UUID, p: RangeParams, self: boolean) =>
    ['att', 'overtime', 'cap-warnings', employmentId, p, self] as const,
  requestCapWarnings: (id: UUID) => ['att', 'overtime', 'cap-warnings', 'request', id] as const,
  // end Dev3 ta-p2-r2
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: overtimeKeys.all });
}

export const useOvertimeRequest = (id: UUID) =>
  useQuery({ queryKey: overtimeKeys.request(id), queryFn: () => overtimeApi.get(id) });

export const useOvertimeRequests = (employmentId: UUID | undefined, p: RangeParams) =>
  useQuery({
    queryKey: overtimeKeys.requests(employmentId ?? '', p),
    queryFn: () => overtimeApi.list(employmentId as UUID, p),
    enabled: !!employmentId,
  });

export const useOvertimeResults = (employmentId: UUID | undefined, p: RangeParams) =>
  useQuery({
    queryKey: overtimeKeys.results(employmentId ?? '', p),
    queryFn: () => overtimeApi.results(employmentId as UUID, p),
    enabled: !!employmentId,
  });

export const useOvertimeCaps = (employmentId: UUID | undefined, date: ISODate) =>
  useQuery({
    queryKey: overtimeKeys.caps(employmentId ?? '', date),
    queryFn: () => overtimeApi.caps(employmentId as UUID, date),
    enabled: !!employmentId,
  });

export const useOvertimeRegime = (legalEntityId: UUID | undefined, date: ISODate) =>
  useQuery({
    queryKey: overtimeKeys.regime(legalEntityId ?? '', date),
    queryFn: () => overtimeApi.regime(legalEntityId as UUID, date),
    enabled: !!legalEntityId,
  });

export const useOvertimeDetections = (employmentId: UUID | undefined, p: RangeParams) =>
  useQuery({
    queryKey: overtimeKeys.detections(employmentId ?? '', p),
    queryFn: () => overtimeApi.detections(employmentId as UUID, p),
    enabled: !!employmentId,
  });

// Dev3 ta-p2-r2 (D-ta-dev3-05): cap warnings of detected drafts (read-only)
export const useOvertimeCapWarnings = (employmentId: UUID | undefined, p: RangeParams, enabled: boolean, self = false) =>
  useQuery({
    queryKey: overtimeKeys.capWarnings(employmentId ?? '', p, self),
    queryFn: () => overtimeApi.capWarnings(employmentId, p, self),
    enabled: enabled && (self || !!employmentId),
  });

export const useRequestCapWarnings = (id: UUID, enabled: boolean) =>
  useQuery({
    queryKey: overtimeKeys.requestCapWarnings(id),
    queryFn: () => overtimeApi.requestCapWarnings(id),
    enabled,
  });
// end Dev3 ta-p2-r2

/** PAY / TOIL of a request before its approval (BR-ATT-050); {@code self} = the ESS endpoint. */
export function useChooseComp(id: UUID, self = false) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (c: CompChoice) => overtimeApi.chooseComp(id, c, self),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: overtimeKeys.all });
      void qc.invalidateQueries({ queryKey: ['att', 'me'] });
    },
  });
}

export function useCreateOvertime() {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: CreateOvertimeRequest) => overtimeApi.create(body), onSuccess: invalidate });
}

export function useOvertimeActions(id: UUID) {
  const invalidate = useInvalidate();
  return {
    consent: useMutation({ mutationFn: (consentMethod?: ConsentMethod | null) => overtimeApi.consent(id, consentMethod), onSuccess: invalidate }),
    submit: useMutation({ mutationFn: (capOverrideReason?: string | null) => overtimeApi.submit(id, capOverrideReason), onSuccess: invalidate }),
    cancel: useMutation({ mutationFn: (reason?: string | null) => overtimeApi.cancel(id, reason), onSuccess: invalidate }),
  };
}
