import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate, UUID } from '@/shared/api';
import {
  commercialApi,
  consoleApi,
  opsApi,
  tenantsApi,
  type AddModule,
  type AssignSubscription,
  type BillingPartyInput,
  type GrantEntitlement,
  type ImportRequest,
  type NoticeDraft,
  type NoticePublish,
  type ProvisionTenant,
  type TenantCommercialView,
} from './api';

/** Everything of the console slice hangs under `['platform', 'console']` (the session is `['platform', 'session']`). */
export const consoleKeys = {
  all: ['platform', 'console'] as const,
  info: () => ['platform', 'console', 'info'] as const,
  catalogue: (p: unknown) => ['platform', 'console', 'catalogue', p] as const,
  tenantList: (p: unknown) => ['platform', 'console', 'tenant-list', p] as const,
  tenant: (id: UUID) => ['platform', 'console', 'tenant', id] as const,
  runs: (id: UUID) => ['platform', 'console', 'tenant', id, 'runs'] as const,
  run: (runId: UUID) => ['platform', 'console', 'run', runId] as const,
  billing: (id: UUID) => ['platform', 'console', 'tenant', id, 'billing'] as const,
  activations: (id: UUID) => ['platform', 'console', 'tenant', id, 'activations'] as const,
  commercial: (id: UUID) => ['platform', 'console', 'tenant', id, 'commercial'] as const,
  usage: (id: UUID, month: string) => ['platform', 'console', 'tenant', id, 'usage', month] as const,
  plans: () => ['platform', 'console', 'plans'] as const,
  jobSummary: () => ['platform', 'console', 'jobs', 'summary'] as const,
  identityRealms: () => ['platform', 'console', 'identity-realms'] as const,
  deadJobs: (p: unknown) => ['platform', 'console', 'jobs', 'dead', p] as const,
  toggles: (id: UUID) => ['platform', 'console', 'tenant', id, 'toggles'] as const,
  quotas: (id: UUID) => ['platform', 'console', 'tenant', id, 'quotas'] as const,
  notices: () => ['platform', 'console', 'notices'] as const,
  bundle: (module: string) => ['platform', 'console', 'bundle', module] as const,
};

// ------------------------------------------------------------------------------------------------ console

export const useConsoleInfo = () => useQuery({ queryKey: consoleKeys.info(), queryFn: consoleApi.info });

export const useCatalogue = (params: { state?: string; q?: string }) =>
  useQuery({ queryKey: consoleKeys.catalogue(params), queryFn: () => consoleApi.catalogue(params) });

/** Tenant picker for the ops pages (`/platform/tenants`, COMMERCIAL_ADMIN or PLATFORM_OPS). */
export const useTenantList = (params: { state?: string; limit?: number } = {}) =>
  useQuery({ queryKey: consoleKeys.tenantList(params), queryFn: () => tenantsApi.list(params) });

// ------------------------------------------------------------------------------------------------ tenants

export const useTenant = (id: UUID) => useQuery({ queryKey: consoleKeys.tenant(id), queryFn: () => tenantsApi.get(id) });

export function useChangeState(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { target: string; reason: string }) => tenantsApi.changeState(id, body),
    onSuccess: (view) => {
      qc.setQueryData(consoleKeys.tenant(id), view);
      void qc.invalidateQueries({ queryKey: ['platform', 'console', 'catalogue'] });
    },
  });
}

export function usePurgeIdentity(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { reason: string }) => tenantsApi.purgeIdentity(id, body),
    onSuccess: () => {
      void qc.invalidateQueries({ queryKey: consoleKeys.tenant(id) });
      void qc.invalidateQueries({ queryKey: consoleKeys.identityRealms() });
    },
  });
}

export function useProvision() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ body, key }: { body: ProvisionTenant; key: string }) => tenantsApi.provision(body, key),
    onSuccess: (run) => {
      qc.setQueryData(consoleKeys.run(run.id), run);
      void qc.invalidateQueries({ queryKey: ['platform', 'console', 'catalogue'] });
    },
  });
}

export const useRuns = (id: UUID) => useQuery({ queryKey: consoleKeys.runs(id), queryFn: () => tenantsApi.runs(id) });

export const useRun = (runId: UUID) => useQuery({ queryKey: consoleKeys.run(runId), queryFn: () => tenantsApi.run(runId) });

export const useBillingParties = (id: UUID) =>
  useQuery({ queryKey: consoleKeys.billing(id), queryFn: () => tenantsApi.billingParties(id) });

export function useSaveBillingParty(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ partyId, version, body }: { partyId?: UUID; version?: number; body: BillingPartyInput }) =>
      partyId != null && version != null
        ? tenantsApi.updateBillingParty(id, partyId, version, body)
        : tenantsApi.addBillingParty(id, body),
    onSuccess: (list) => qc.setQueryData(consoleKeys.billing(id), list),
  });
}

export const useActivations = (id: UUID) =>
  useQuery({ queryKey: consoleKeys.activations(id), queryFn: () => tenantsApi.activations(id) });

export function useResendActivation(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => tenantsApi.resendActivation(id),
    onSuccess: (list) => qc.setQueryData(consoleKeys.activations(id), list),
  });
}

// ------------------------------------------------------------------------------------------------ commercial

export const usePlans = (enabled = true) =>
  useQuery({ queryKey: consoleKeys.plans(), queryFn: commercialApi.plans, enabled, staleTime: 5 * 60_000 });

export const useCommercial = (id: UUID) =>
  useQuery({ queryKey: consoleKeys.commercial(id), queryFn: () => commercialApi.tenant(id) });

export const useUsage = (id: UUID, month: string) =>
  useQuery({ queryKey: consoleKeys.usage(id, month), queryFn: () => commercialApi.usage(id, month) });

/** Every commercial change answers the whole view: it replaces the cache. */
function useCommercialMutation<V>(id: UUID, fn: (v: V) => Promise<TenantCommercialView>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSuccess: (view) => qc.setQueryData(consoleKeys.commercial(id), view),
  });
}

export const useAssignSubscription = (id: UUID) =>
  useCommercialMutation(id, (body: AssignSubscription) => commercialApi.assign(id, body));
export const useGrantEntitlement = (id: UUID) =>
  useCommercialMutation(id, (body: GrantEntitlement) => commercialApi.grant(id, body));
export const useEndEntitlement = (id: UUID) =>
  useCommercialMutation(id, (v: { entitlementId: UUID; validTo: ISODate | null }) =>
    commercialApi.endEntitlement(id, v.entitlementId, v.validTo),
  );
export const useAddModule = (id: UUID) => useCommercialMutation(id, (body: AddModule) => commercialApi.addModule(id, body));
export const useEndModule = (id: UUID) =>
  useCommercialMutation(id, (v: { itemId: UUID; lastDay: ISODate | null }) => commercialApi.endModule(id, v.itemId, v.lastDay));

// ------------------------------------------------------------------------------------------------ operations

export const useJobSummary = () => useQuery({ queryKey: consoleKeys.jobSummary(), queryFn: opsApi.jobSummary });

export const useDeadJobs = (params: { queue?: string; tenantId?: UUID; limit?: number }) =>
  useQuery({ queryKey: consoleKeys.deadJobs(params), queryFn: () => opsApi.deadJobs(params) });

export function useResolveJob() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { action: 'replay' | 'discard'; tenantId: UUID; jobId: UUID; reason: string }) =>
      v.action === 'replay' ? opsApi.replay(v.tenantId, v.jobId, v.reason) : opsApi.discard(v.tenantId, v.jobId, v.reason),
    onSuccess: () => void qc.invalidateQueries({ queryKey: ['platform', 'console', 'jobs'] }),
  });
}

export const useRunMaintenance = () => useMutation({ mutationFn: opsApi.maintenance });

export const useIdentityRealms = () => useQuery({ queryKey: consoleKeys.identityRealms(), queryFn: opsApi.identityRealms });

/** Syncs now; the report of the run replaces the status list. */
export function useSyncIdentityRealms() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: opsApi.syncIdentityRealms,
    onSuccess: (report, vars) => {
      if (!vars.tenantId) qc.setQueryData(consoleKeys.identityRealms(), report);
      else void qc.invalidateQueries({ queryKey: consoleKeys.identityRealms() });
    },
  });
}

export const useToggles = (id: UUID | undefined) =>
  useQuery({ queryKey: consoleKeys.toggles(id ?? ''), queryFn: () => opsApi.toggles(id as UUID), enabled: !!id });

export function useSetRing(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (body: { ring: string; reason: string }) => opsApi.setRing(id, body),
    onSuccess: (v) => qc.setQueryData(consoleKeys.toggles(id), v),
  });
}

export const useQuotas = (id: UUID | undefined) =>
  useQuery({ queryKey: consoleKeys.quotas(id ?? ''), queryFn: () => opsApi.quotas(id as UUID), enabled: !!id });

export function useSetQuota(id: UUID) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (v: { key: string; limit: number | null; reason: string }) =>
      opsApi.setQuota(id, v.key, { limit: v.limit, reason: v.reason }),
    onSuccess: (list) => qc.setQueryData(consoleKeys.quotas(id), list),
  });
}

export const useNotices = () => useQuery({ queryKey: consoleKeys.notices(), queryFn: opsApi.notices });

function useNoticeMutation<V>(fn: (v: V) => Promise<unknown>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: consoleKeys.notices() }) });
}

export const useCreateNotice = () => useNoticeMutation((d: NoticeDraft) => opsApi.createNotice(d));
export const usePublishNotice = () =>
  useNoticeMutation((v: { id: UUID; body: NoticePublish }) => opsApi.publishNotice(v.id, v.body));
export const useCancelNotice = () => useNoticeMutation((id: UUID) => opsApi.cancelNotice(id));

export const useExportBundle = () => useMutation({ mutationFn: (module: string) => opsApi.exportBundle(module) });
export const useImportBundle = () =>
  useMutation({ mutationFn: (v: { module: string; body: ImportRequest }) => opsApi.importBundle(v.module, v.body) });
