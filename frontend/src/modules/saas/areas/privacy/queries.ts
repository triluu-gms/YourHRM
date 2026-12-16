import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISOInstant, UUID } from '@/shared/api';
import {
  identityApi,
  lookupApi,
  privacyApi,
  supportApi,
  type AccessLogFilter,
  type ConsentRequest,
  type DefinePurpose,
  type DsrCompletion,
  type DsrView,
  type IdentityPolicy,
  type NoticeRequest,
  type OpenDsr,
  type PolicyView,
  type SsoConnectionRequest,
} from './api';

/** Everything of this area hangs under `['saas', 'privacy' | 'identity' | 'support' | 'lookup']`. */
export const privacyKeys = {
  privacy: ['saas', 'privacy'] as const,
  inventory: ['saas', 'privacy', 'inventory'] as const,
  retention: ['saas', 'privacy', 'retention'] as const,
  dpia: ['saas', 'privacy', 'dpia'] as const,
  incidents: ['saas', 'privacy', 'incidents'] as const,
  purposes: ['saas', 'privacy', 'purposes'] as const,
  notices: (purpose?: string) => ['saas', 'privacy', 'notices', purpose ?? ''] as const,
  register: (p: unknown) => ['saas', 'privacy', 'register', p] as const,
  subject: (type: string, id: UUID) => ['saas', 'privacy', 'subject', type, id] as const,
  history: (type: string, id: UUID) => ['saas', 'privacy', 'history', type, id] as const,
  dsrs: ['saas', 'privacy', 'dsr'] as const,
  dsrList: (p: unknown) => ['saas', 'privacy', 'dsr', 'list', p] as const,
  dsr: (id: UUID) => ['saas', 'privacy', 'dsr', 'one', id] as const,
  identity: ['saas', 'identity'] as const,
  policy: ['saas', 'identity', 'policy'] as const,
  activations: (p: unknown) => ['saas', 'identity', 'activations', p] as const,
  withoutEmail: ['saas', 'identity', 'without-email'] as const,
  report: (p: unknown) => ['saas', 'identity', 'report', p] as const,
  sso: ['saas', 'identity', 'sso'] as const,
  ssoConnections: ['saas', 'identity', 'sso', 'connections'] as const,
  ssoPolicy: ['saas', 'identity', 'sso', 'policy'] as const,
  support: ['saas', 'support'] as const,
  grants: (status?: string) => ['saas', 'support', 'grants', status ?? ''] as const,
  accessLog: (f: unknown) => ['saas', 'support', 'access-log', f] as const,
  users: (p: unknown) => ['saas', 'lookup', 'users', p] as const,
  user: (id: UUID) => ['saas', 'lookup', 'user', id] as const,
  roles: ['saas', 'lookup', 'roles'] as const,
  employees: (q: string) => ['saas', 'lookup', 'employees', q] as const,
  person: (id: UUID) => ['saas', 'lookup', 'person', id] as const,
};

const LONG = 10 * 60_000;

// ------------------------------------------------------------------------------------------------ privacy

export const useInventory = () => useQuery({ queryKey: privacyKeys.inventory, queryFn: privacyApi.inventory });
export const useRetentionRegister = () => useQuery({ queryKey: privacyKeys.retention, queryFn: privacyApi.retention });
export const useDpia = () => useQuery({ queryKey: privacyKeys.dpia, queryFn: privacyApi.dpia });
export const useIncidents = () => useQuery({ queryKey: privacyKeys.incidents, queryFn: privacyApi.incidents });
export const usePurposes = () => useQuery({ queryKey: privacyKeys.purposes, queryFn: privacyApi.purposes });
export const useNotices = (purpose?: string) =>
  useQuery({ queryKey: privacyKeys.notices(purpose), queryFn: () => privacyApi.notices(purpose), enabled: !!purpose });

export const useConsentRegister = (params: { purpose?: string; status?: string; limit?: number }) =>
  useQuery({ queryKey: privacyKeys.register(params), queryFn: () => privacyApi.register(params), placeholderData: keepPreviousData });

export const useSubjectConsents = (subjectType: string, subjectId: UUID | undefined) =>
  useQuery({
    queryKey: privacyKeys.subject(subjectType, subjectId ?? ''),
    queryFn: () => privacyApi.subject(subjectType, subjectId as UUID),
    enabled: !!subjectId,
  });

export const useConsentHistory = (subjectType: string, subjectId: UUID | undefined) =>
  useQuery({
    queryKey: privacyKeys.history(subjectType, subjectId ?? ''),
    queryFn: () => privacyApi.history(subjectType, subjectId as UUID),
    enabled: !!subjectId,
  });

export function useDefinePurpose() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: DefinePurpose) => privacyApi.definePurpose(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.purposes }),
  });
}

export function useSaveNotice(purpose: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, body }: { id?: UUID; body: NoticeRequest }) =>
      id ? privacyApi.updateNotice(id, body) : privacyApi.createNotice(purpose, body),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.notices(purpose) }),
  });
}

export function usePublishNotice(purpose: string) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, version }: { id: UUID; version: number }) => privacyApi.publishNotice(id, version),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: privacyKeys.notices(purpose) });
      void qc.invalidateQueries({ queryKey: privacyKeys.purposes });
    },
  });
}

export function useConsentAction() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ withdraw, body }: { withdraw: boolean; body: ConsentRequest }) =>
      withdraw ? privacyApi.withdrawConsent(body) : privacyApi.recordConsent(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.privacy }),
  });
}

export const useDsrList = (params: { status?: string; subjectId?: UUID }) =>
  useQuery({ queryKey: privacyKeys.dsrList(params), queryFn: () => privacyApi.dsrList(params), placeholderData: keepPreviousData });

export const useDsr = (id: UUID) => useQuery({ queryKey: privacyKeys.dsr(id), queryFn: () => privacyApi.dsr(id) });

export function useOpenDsr() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: OpenDsr) => privacyApi.openDsr(body),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.dsrs }),
  });
}

/** One DSR step (verify / approve / reject / complete); the answer replaces the cached request. */
export function useDsrStep(id: UUID) {
  const qc = useQueryClient();
  const done = (v: DsrView) => {
    qc.setQueryData(privacyKeys.dsr(id), v);
    void qc.invalidateQueries({ queryKey: [...privacyKeys.dsrs, 'list'] });
  };
  return {
    verify: useMutation({ mutationFn: (method: string) => privacyApi.verifyDsr(id, method), onSuccess: done }),
    approve: useMutation({ mutationFn: (note?: string | null) => privacyApi.approveDsr(id, note), onSuccess: done }),
    reject: useMutation({ mutationFn: (note: string) => privacyApi.rejectDsr(id, note), onSuccess: done }),
    complete: useMutation({ mutationFn: (body: DsrCompletion) => privacyApi.completeDsr(id, body), onSuccess: done }),
    retry: useMutation({ mutationFn: () => privacyApi.retryDsr(id), onSuccess: done }),
  };
}

// ------------------------------------------------------------------------------------------------ identity

export const usePolicy = () => useQuery({ queryKey: privacyKeys.policy, queryFn: identityApi.policy });

export function useUpdatePolicy() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ policy, version }: { policy: IdentityPolicy; version: number }) => identityApi.updatePolicy(policy, version),
    onSuccess: (v: PolicyView) => qc.setQueryData(privacyKeys.policy, v),
  });
}

export function usePushPolicy() {
  const qc = useQueryClient();
  return useMutation({ mutationFn: identityApi.pushPolicy, onSuccess: (v: PolicyView) => qc.setQueryData(privacyKeys.policy, v) });
}

export const useSsoConnections = () => useQuery({ queryKey: privacyKeys.ssoConnections, queryFn: identityApi.ssoConnections });
export const useSsoPolicy = () => useQuery({ queryKey: privacyKeys.ssoPolicy, queryFn: identityApi.ssoPolicy });

/** Every SSO write refreshes both the connections and the policy (its `enabledConnections`). */
export function useSsoCommands() {
  const qc = useQueryClient();
  const done = () => qc.invalidateQueries({ queryKey: privacyKeys.sso });
  return {
    save: useMutation({
      mutationFn: ({ id, version, body }: { id?: UUID; version?: number; body: SsoConnectionRequest }) =>
        id ? identityApi.updateSso(id, version ?? 0, body) : identityApi.createSso(body),
      onSuccess: done,
    }),
    push: useMutation({ mutationFn: (id: UUID) => identityApi.pushSso(id), onSuccess: done }),
    test: useMutation({ mutationFn: (id: UUID) => identityApi.testSso(id), onSuccess: done }),
    remove: useMutation({ mutationFn: (id: UUID) => identityApi.deleteSso(id), onSuccess: done }),
    policy: useMutation({ mutationFn: identityApi.updateSsoPolicy, onSuccess: done }),
  };
}

export const useEnforceMfa = () => useMutation({ mutationFn: identityApi.enforceMfa });
export const useForceLogout = () => useMutation({ mutationFn: (id: UUID) => identityApi.forceLogout(id) });
export const useLogoutAll = () => useMutation({ mutationFn: identityApi.logoutAll });
export const useResetMfa = () => useMutation({ mutationFn: (id: UUID) => identityApi.resetMfa(id) });

export const useActivations = (params: { batchId?: UUID; status?: string }) =>
  useQuery({ queryKey: privacyKeys.activations(params), queryFn: () => identityApi.activations(params), placeholderData: keepPreviousData });

export const useWithoutEmail = () => useQuery({ queryKey: privacyKeys.withoutEmail, queryFn: identityApi.withoutEmail });

export function useActivate() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (ids: UUID[]) => identityApi.activate(ids),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.identity }),
  });
}

export function useResendActivation() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: UUID) => identityApi.resend(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.identity }),
  });
}

export const useSecurityReport = (params: { from?: ISOInstant; to?: ISOInstant }) =>
  useQuery({ queryKey: privacyKeys.report(params), queryFn: () => identityApi.report(params), placeholderData: keepPreviousData });

// ------------------------------------------------------------------------------------------------ support

export const useGrants = (status?: string) =>
  useQuery({ queryKey: privacyKeys.grants(status), queryFn: () => supportApi.grants(status), placeholderData: keepPreviousData });

export function useRevokeGrant() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (id: UUID) => supportApi.revoke(id),
    onSuccess: () => qc.invalidateQueries({ queryKey: privacyKeys.support }),
  });
}

export const useAccessLog = (filter: AccessLogFilter) =>
  useQuery({ queryKey: privacyKeys.accessLog(filter), queryFn: () => supportApi.accessLog(filter), placeholderData: keepPreviousData });

// ------------------------------------------------------------------------------------------------ lookups

export const useUsers = (params: { q?: string; status?: string; page?: number; size?: number }, enabled = true) =>
  useQuery({ queryKey: privacyKeys.users(params), queryFn: () => lookupApi.users(params), placeholderData: keepPreviousData, enabled });

export const useUser = (id: UUID | null | undefined) =>
  useQuery({ queryKey: privacyKeys.user(id ?? ''), queryFn: () => lookupApi.user(id as UUID), enabled: !!id, staleTime: LONG, retry: false });

export const useRoles = () => useQuery({ queryKey: privacyKeys.roles, queryFn: lookupApi.roles, staleTime: LONG });

export const useEmployeeSearch = (q: string) =>
  useQuery({ queryKey: privacyKeys.employees(q), queryFn: () => lookupApi.employees(q || undefined), staleTime: 60_000 });

export const usePerson = (id: UUID | null | undefined) =>
  useQuery({ queryKey: privacyKeys.person(id ?? ''), queryFn: () => lookupApi.person(id as UUID), enabled: !!id, staleTime: LONG, retry: false });
