import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { policyApi, type OtAgreementInput, type PolicyAssignmentInput, type PolicyKind, type PolicySetInput } from './api';

export const policyKeys = {
  all: ['att', 'policy'] as const,
  sets: (kind?: PolicyKind) => ['att', 'policy', 'sets', kind ?? ''] as const,
  assignments: (kind?: PolicyKind) => ['att', 'policy', 'assignments', kind ?? ''] as const,
  // Dev3 ta-p2-r2 (D-ta-dev3-04)
  agreements: (legalEntityId: UUID) => ['att', 'policy', 'ot-agreements', legalEntityId] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: policyKeys.all });
}

export const usePolicySets = (kind?: PolicyKind) =>
  useQuery({ queryKey: policyKeys.sets(kind), queryFn: () => policyApi.sets(kind) });

export const usePolicyAssignments = (kind?: PolicyKind) =>
  useQuery({ queryKey: policyKeys.assignments(kind), queryFn: () => policyApi.assignments(kind) });

export function useSavePolicySet() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, body }: { id?: UUID; body: PolicySetInput }) =>
      id ? policyApi.updateSet(id, body) : policyApi.createSet(body),
    onSuccess: invalidate,
  });
}

export function useAssignPolicy() {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: (body: PolicyAssignmentInput) => policyApi.assign(body), onSuccess: invalidate });
}

export function useEndAssignment() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, validTo, version }: { id: UUID; validTo: ISODate; version: number }) =>
      policyApi.end(id, validTo, version),
    onSuccess: invalidate,
  });
}

// Dev3 ta-p2-r2 (D-ta-dev3-04): collective overtime agreements of a legal entity
export const useOtAgreements = (legalEntityId: UUID | undefined) =>
  useQuery({
    queryKey: policyKeys.agreements(legalEntityId ?? ''),
    queryFn: () => policyApi.agreements(legalEntityId as UUID),
    enabled: !!legalEntityId,
  });

export function useCreateOtAgreement() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ legalEntityId, body }: { legalEntityId: UUID; body: OtAgreementInput }) =>
      policyApi.createAgreement(legalEntityId, body),
    onSuccess: invalidate,
  });
}

export function useEndOtAgreement() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, validTo, version }: { id: UUID; validTo: ISODate; version: number }) =>
      policyApi.endAgreement(id, validTo, version),
    onSuccess: invalidate,
  });
}
// end Dev3 ta-p2-r2
