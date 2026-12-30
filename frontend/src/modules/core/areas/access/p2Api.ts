import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import type { AssignmentScopeType, AssignmentView } from './api';

// Dev3 core-p2: time-bound privileged grants (BR-CORE-036) and segregation of duties (BR-CORE-037).

// ------------------------------------------------------------------------------------------------ grant requests

export const GRANT_REQUEST_STATUSES = ['PENDING', 'APPROVED', 'REJECTED', 'WITHDRAWN', 'CANCELLED', 'FAILED'] as const;
export type GrantRequestStatus = (typeof GRANT_REQUEST_STATUSES)[number];

/** `SodService.Conflict`. */
export interface SodConflict {
  ruleCode: string;
  ruleName: string;
  enforcement: 'BLOCK' | 'WARN';
  permissionA: string;
  permissionB: string;
}

/** `RoleGrantService.RequestView`. */
export interface GrantRequestView {
  id: UUID;
  userId: UUID;
  userLogin: string;
  roleId: UUID;
  roleCode: string;
  roleName: string;
  scopeType: AssignmentScopeType;
  scopeIds: UUID[];
  includeSubtree: boolean;
  validFrom: ISODate;
  validTo?: ISODate | null;
  reason: string;
  status: GrantRequestStatus;
  workflowInstanceId?: UUID | null;
  assignmentId?: UUID | null;
  sodWarnings?: SodConflict[] | null;
  requestedBy: UUID;
  createdAt: ISOInstant;
  decidedAt?: ISOInstant | null;
  decisionNote?: string | null;
}

/**
 * `POST /users/{id}/role-assignments` answers 201 with the assignment, or 202 with a pending request when the role is
 * privileged and needs approval. The two bodies differ: only a request carries `reason` and a request `status`.
 */
export function isGrantRequest(body: AssignmentView | GrantRequestView): body is GrantRequestView {
  return typeof (body as GrantRequestView).reason === 'string' && 'workflowInstanceId' in body;
}

export const grantRequestsApi = {
  list: (status?: GrantRequestStatus, userId?: UUID) =>
    http.get<GrantRequestView[]>('/core/role-grant-requests', { params: { status, userId } }),
  withdraw: (id: UUID) => http.post<GrantRequestView>(`/core/role-grant-requests/${id}/withdraw`),
};

// ------------------------------------------------------------------------------------------------ SoD rules

export const SOD_RULE_TYPES = ['PERMISSION_PAIR', 'SAME_ACTOR'] as const;
export const SOD_ENFORCEMENTS = ['BLOCK', 'WARN'] as const;

/** `SodService.RuleView`. */
export interface SodRule {
  id: UUID;
  code: string;
  name: string;
  ruleType: (typeof SOD_RULE_TYPES)[number];
  permissionA: string;
  permissionB: string;
  processTypeCode?: string | null;
  enforcement: (typeof SOD_ENFORCEMENTS)[number];
  system: boolean;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
}

export type SodRuleInput = Omit<SodRule, 'id' | 'system' | 'version'> & { version?: number };

/** `SodService.UserConflict`. */
export interface UserConflict extends SodConflict {
  userId: UUID;
  login: string;
  displayName?: string | null;
  rolesA: string[];
  rolesB: string[];
}

export const sodApi = {
  list: () => http.get<SodRule[]>('/core/sod-rules'),
  create: (body: SodRuleInput) => http.post<SodRule>('/core/sod-rules', body),
  update: (id: UUID, body: SodRuleInput) => http.put<SodRule>(`/core/sod-rules/${id}`, body),
  remove: (id: UUID) => http.delete(`/core/sod-rules/${id}`),
  conflicts: () => http.get<UserConflict[]>('/core/sod-rules/conflicts'),
};

// ------------------------------------------------------------------------------------------------ queries

export const accessP2Keys = {
  grantRequests: ['core', 'access', 'grant-requests'] as const,
  grantRequestList: (status?: GrantRequestStatus) => ['core', 'access', 'grant-requests', { status }] as const,
  sodRules: ['core', 'access', 'sod-rules'] as const,
  sodConflicts: ['core', 'access', 'sod-conflicts'] as const,
};

export function useGrantRequests(status?: GrantRequestStatus) {
  return useQuery({ queryKey: accessP2Keys.grantRequestList(status), queryFn: () => grantRequestsApi.list(status) });
}

export function useWithdrawGrantRequest() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: UUID) => grantRequestsApi.withdraw(id),
    onSettled: () => void qc.invalidateQueries({ queryKey: accessP2Keys.grantRequests }),
  });
}

export function useSodRules() {
  return useQuery({ queryKey: accessP2Keys.sodRules, queryFn: sodApi.list });
}

export function useSodConflicts(enabled: boolean) {
  return useQuery({ queryKey: accessP2Keys.sodConflicts, queryFn: sodApi.conflicts, enabled });
}

export function useSaveSodRule() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, body }: { id?: UUID; body: SodRuleInput }) => (id ? sodApi.update(id, body) : sodApi.create(body)),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: accessP2Keys.sodRules });
      void qc.invalidateQueries({ queryKey: accessP2Keys.sodConflicts });
    },
  });
}

export function useDeleteSodRule() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: UUID) => sodApi.remove(id),
    onSettled: () => void qc.invalidateQueries({ queryKey: accessP2Keys.sodRules }),
  });
}
