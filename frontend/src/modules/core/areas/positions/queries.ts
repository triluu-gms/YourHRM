import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  headcountProposalsApi,
  positionsApi,
  type ApplyProposalRequest,
  type DismissProposalRequest,
  type ChangePositionRequest,
  type CreatePositionRequest,
  type OccupancyParams,
  type PositionListParams,
  type PositionStatusRequest,
} from './api';

export const positionKeys = {
  all: ['core', 'positions'] as const,
  list: (params: PositionListParams) => ['core', 'positions', 'list', params] as const,
  occupancy: (params: OccupancyParams) => ['core', 'positions', 'occupancy', params] as const,
  history: (id: UUID) => ['core', 'positions', 'history', id] as const,
  holders: (id: UUID, asOf?: ISODate) => ['core', 'positions', 'holders', id, asOf] as const,
};

export function usePositions(params: PositionListParams, enabled = true) {
  return useQuery({ queryKey: positionKeys.list(params), queryFn: () => positionsApi.list(params), enabled });
}

export function useOccupancy(params: OccupancyParams) {
  return useQuery({ queryKey: positionKeys.occupancy(params), queryFn: () => positionsApi.occupancy(params) });
}

export function usePositionHistory(id: UUID | undefined) {
  return useQuery({
    queryKey: positionKeys.history(id ?? ''),
    queryFn: () => positionsApi.history(id!),
    enabled: !!id,
  });
}

export function usePositionHolders(id: UUID | undefined, asOf?: ISODate) {
  return useQuery({
    queryKey: positionKeys.holders(id ?? '', asOf),
    queryFn: () => positionsApi.holders(id!, asOf),
    enabled: !!id,
  });
}

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: positionKeys.all });
}

export function useCreatePosition() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: (body: CreatePositionRequest) => positionsApi.create(body),
    onSuccess: invalidate,
  });
}

export function useChangePosition() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, body }: { id: UUID; body: ChangePositionRequest }) => positionsApi.changeFrom(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}

export function useChangePositionStatus() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, body }: { id: UUID; body: PositionStatusRequest }) => positionsApi.changeStatus(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}

export function useRemovePlannedPosition() {
  const invalidate = useInvalidate();
  return useMutation({
    mutationFn: ({ id, versionId, version }: { id: UUID; versionId: UUID; version: number }) =>
      positionsApi.removePlannedVersion(id, versionId, version),
    onSuccess: invalidate,
  });
}

// ------------------------------------------------------------------------------------------------ headcount proposals

export const proposalKeys = {
  all: ['core', 'headcount-proposals'] as const,
  list: (status?: string) => ['core', 'headcount-proposals', 'list', status] as const,
  detail: (id: UUID) => ['core', 'headcount-proposals', 'detail', id] as const,
};

export function useHeadcountProposals(status?: string) {
  return useQuery({ queryKey: proposalKeys.list(status), queryFn: () => headcountProposalsApi.list(status) });
}

export function useHeadcountProposal(id: UUID | undefined) {
  return useQuery({
    queryKey: proposalKeys.detail(id ?? ''),
    queryFn: () => headcountProposalsApi.get(id!),
    enabled: !!id,
  });
}

function useInvalidateProposals() {
  const qc = useQueryClient();
  return () => {
    void qc.invalidateQueries({ queryKey: proposalKeys.all });
    void qc.invalidateQueries({ queryKey: positionKeys.all });
  };
}

export function useApplyProposal() {
  const invalidate = useInvalidateProposals();
  return useMutation({
    mutationFn: ({ id, body }: { id: UUID; body: ApplyProposalRequest }) => headcountProposalsApi.apply(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}

export function useDismissProposal() {
  const invalidate = useInvalidateProposals();
  return useMutation({
    mutationFn: ({ id, body }: { id: UUID; body: DismissProposalRequest }) => headcountProposalsApi.dismiss(id, body),
    onSuccess: invalidate,
    onError: invalidate,
  });
}
