import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import { payGroupsApi, type AssignBody, type PayGroupBody, type RuleBody, type StdDayMethod } from './api';

/** Pay groups, calendars, access, rules and assignments all hang under `['pay', 'pay-groups']`. */
export const groupKeys = {
  all: ['pay', 'pay-groups'] as const,
  list: (legalEntityId?: UUID, status?: string) => ['pay', 'pay-groups', 'list', legalEntityId ?? '', status ?? ''] as const,
  one: (id: UUID) => ['pay', 'pay-groups', 'one', id] as const,
  calendars: (id: UUID) => ['pay', 'pay-groups', 'calendars', id] as const,
  access: (id: UUID) => ['pay', 'pay-groups', 'access', id] as const,
  lock: (le: UUID, asOf: ISODate) => ['pay', 'pay-groups', 'lock', le, asOf] as const,
  bankAccounts: (le: UUID) => ['pay', 'pay-groups', 'bank-accounts', le] as const,
  rules: (le?: UUID, g?: UUID) => ['pay', 'pay-groups', 'rules', le ?? '', g ?? ''] as const,
  assignments: (employmentId: UUID, withCancelled: boolean) => ['pay', 'pay-groups', 'assignments', employmentId, withCancelled] as const,
  unassigned: (le?: UUID, asOf?: ISODate) => ['pay', 'pay-groups', 'unassigned', le ?? '', asOf ?? ''] as const,
};

export const usePayGroups = (legalEntityId?: UUID, status?: string) =>
  useQuery({ queryKey: groupKeys.list(legalEntityId, status), queryFn: () => payGroupsApi.list({ legalEntityId, status }) });
export const usePayGroup = (id: UUID) => useQuery({ queryKey: groupKeys.one(id), queryFn: () => payGroupsApi.get(id) });
export const useCalendars = (id: UUID) => useQuery({ queryKey: groupKeys.calendars(id), queryFn: () => payGroupsApi.calendars(id) });
export const useAccess = (id: UUID, enabled: boolean) =>
  useQuery({ queryKey: groupKeys.access(id), queryFn: () => payGroupsApi.access(id), enabled });
export const useLockStatus = (legalEntityId: UUID, asOf: ISODate) =>
  useQuery({ queryKey: groupKeys.lock(legalEntityId, asOf), queryFn: () => payGroupsApi.lockStatus(legalEntityId, asOf) });
export const useBankAccounts = (legalEntityId: UUID | undefined) =>
  useQuery({
    queryKey: groupKeys.bankAccounts(legalEntityId ?? ''),
    queryFn: () => payGroupsApi.bankAccounts(legalEntityId ?? ''),
    enabled: !!legalEntityId,
    staleTime: 5 * 60_000,
  });
export const useRules = (legalEntityId?: UUID, payGroupId?: UUID) =>
  useQuery({ queryKey: groupKeys.rules(legalEntityId, payGroupId), queryFn: () => payGroupsApi.rules({ legalEntityId, payGroupId }) });
export const useAssignments = (employmentId: UUID | undefined, withCancelled: boolean) =>
  useQuery({
    queryKey: groupKeys.assignments(employmentId ?? '', withCancelled),
    queryFn: () => payGroupsApi.assignments(employmentId ?? '', withCancelled),
    enabled: !!employmentId,
  });
export const useUnassigned = (legalEntityId?: UUID, asOf?: ISODate) =>
  useQuery({ queryKey: groupKeys.unassigned(legalEntityId, asOf), queryFn: () => payGroupsApi.unassigned({ legalEntityId, asOf }) });

function useInvalidating<A, R>(fn: (a: A) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: groupKeys.all }) });
}

export const useCreatePayGroup = () => useInvalidating((b: PayGroupBody) => payGroupsApi.create(b));
export const useUpdatePayGroup = (id: UUID) => useInvalidating((b: PayGroupBody) => payGroupsApi.update(id, b));
export const useChangeStdDayMethod = (id: UUID) =>
  useInvalidating((b: { stdDayMethod: StdDayMethod; stdDayValue?: number | null; effectiveFrom: ISODate; version: number }) =>
    payGroupsApi.changeStdDayMethod(id, b),
  );
export const useGenerateCalendar = (id: UUID) => useInvalidating((year: number) => payGroupsApi.generate(id, year));
export const usePublishCalendar = (id: UUID) => useInvalidating((year: number) => payGroupsApi.publish(id, year));
export const useGrantAccess = (id: UUID) =>
  useInvalidating((b: { userAccountId: UUID; note?: string | null }) => payGroupsApi.grant(id, b));
export const useRevokeAccess = (id: UUID) => useInvalidating((userAccountId: UUID) => payGroupsApi.revoke(id, userAccountId));
export const useSaveRule = () =>
  useInvalidating(({ id, body }: { id?: UUID; body: RuleBody }) => (id ? payGroupsApi.updateRule(id, body) : payGroupsApi.createRule(body)));
export const useAssign = () => useInvalidating((b: AssignBody) => payGroupsApi.assign(b));
export const useCancelAssignment = () => useInvalidating((id: UUID) => payGroupsApi.cancelAssignment(id));
export const useApplyRules = () =>
  useInvalidating((b: { legalEntityId: UUID; asOf?: ISODate | null }) => payGroupsApi.applyRules(b));
