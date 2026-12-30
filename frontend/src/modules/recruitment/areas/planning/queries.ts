import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { UUID } from '@/shared/api';
import {
  lookupApi,
  openingsApi,
  plansApi,
  reportsApi,
  requisitionsApi,
  type CreatePlanRequest,
  type LineRequest,
  type OpeningRequest,
  type PostingRequest,
  type RequisitionRequest,
} from './api';

/** Everything of this area hangs under `['rec', 'planning']` so one invalidation refreshes every view. */
export const planningKeys = {
  all: ['rec', 'planning'] as const,
  plans: (p?: object) => ['rec', 'planning', 'plans', p ?? {}] as const,
  plan: (id: UUID) => ['rec', 'planning', 'plan', id] as const,
  actuals: (id: UUID) => ['rec', 'planning', 'plan', id, 'actuals'] as const,
  requisitions: (p?: object) => ['rec', 'planning', 'requisitions', p ?? {}] as const,
  requisition: (id: UUID) => ['rec', 'planning', 'requisition', id] as const,
  planCheck: (id: UUID) => ['rec', 'planning', 'requisition', id, 'plan-check'] as const,
  openings: (p?: object) => ['rec', 'planning', 'openings', p ?? {}] as const,
  opening: (id: UUID) => ['rec', 'planning', 'opening', id] as const,
  ageing: (p?: object) => ['rec', 'planning', 'reports', 'ageing', p ?? {}] as const,
  planVsActual: (p?: object) => ['rec', 'planning', 'reports', 'plan-vs-actual', p ?? {}] as const,
};

function useInvalidate() {
  const qc = useQueryClient();
  return () => void qc.invalidateQueries({ queryKey: planningKeys.all });
}

/** A mutation that refreshes the whole area on success. */
function useAreaMutation<A, R>(fn: (args: A) => Promise<R>) {
  const invalidate = useInvalidate();
  return useMutation({ mutationFn: fn, onSuccess: invalidate });
}

// lookups
const LONG = 5 * 60 * 1000;
export const useLegalEntities = () =>
  useQuery({ queryKey: ['rec', 'lookup', 'legal-entities'], queryFn: lookupApi.legalEntities, staleTime: LONG });
export const useOrgUnits = () => useQuery({ queryKey: ['rec', 'lookup', 'org-units'], queryFn: lookupApi.orgUnits, staleTime: LONG });

// plans
export const usePlans = (p?: { legalEntityId?: UUID; status?: string }) =>
  useQuery({ queryKey: planningKeys.plans(p), queryFn: () => plansApi.list(p) });
export const usePlan = (id: UUID) => useQuery({ queryKey: planningKeys.plan(id), queryFn: () => plansApi.get(id) });
export const usePlanActuals = (id: UUID, enabled = true) =>
  useQuery({ queryKey: planningKeys.actuals(id), queryFn: () => plansApi.actuals(id), enabled });
export const useCreatePlan = () => useAreaMutation((b: CreatePlanRequest) => plansApi.create(b));
export const useAddLine = (id: UUID) => useAreaMutation((b: LineRequest) => plansApi.addLine(id, b));
export const useDeleteLine = (id: UUID) => useAreaMutation((lineId: UUID) => plansApi.deleteLine(id, lineId));
export const useConfirmRemap = (id: UUID) => useAreaMutation((lineId: UUID) => plansApi.confirmRemap(id, lineId));
export const usePrefill = (id: UUID) => useAreaMutation(() => plansApi.prefill(id));
export const useSubmitPlan = (id: UUID) => useAreaMutation(() => plansApi.submit(id));
export const useRevisePlan = (id: UUID) => useAreaMutation((reason: string) => plansApi.revise(id, reason));
export const useDeletePlan = () => useAreaMutation((id: UUID) => plansApi.remove(id));

// requisitions
export const useRequisitions = (p?: { status?: string; legalEntityId?: UUID; orgUnitId?: UUID }) =>
  useQuery({ queryKey: planningKeys.requisitions(p), queryFn: () => requisitionsApi.list(p) });
export const useRequisition = (id: UUID) => useQuery({ queryKey: planningKeys.requisition(id), queryFn: () => requisitionsApi.get(id) });
export const usePlanCheck = (id: UUID) => useQuery({ queryKey: planningKeys.planCheck(id), queryFn: () => requisitionsApi.planCheck(id) });
export const useCreateRequisition = () => useAreaMutation((b: RequisitionRequest) => requisitionsApi.create(b));
export const useRequisitionAction = (id: UUID) =>
  useAreaMutation((a: { action: 'submit' | 'hold' | 'resume' | 'close' | 'cancel'; reason?: string }) => {
    switch (a.action) {
      case 'submit':
        return requisitionsApi.submit(id);
      case 'hold':
        return requisitionsApi.hold(id, a.reason);
      case 'resume':
        return requisitionsApi.resume(id);
      case 'close':
        return requisitionsApi.close(id, a.reason ?? 'NO_LONGER_NEEDED');
      default:
        return requisitionsApi.cancel(id, a.reason ?? 'NO_LONGER_NEEDED');
    }
  });

// openings and postings
export const useOpenings = (p?: { status?: string; requisitionId?: UUID }) =>
  useQuery({ queryKey: planningKeys.openings(p), queryFn: () => openingsApi.list(p) });
export const useOpening = (id: UUID) => useQuery({ queryKey: planningKeys.opening(id), queryFn: () => openingsApi.get(id) });
export const useCreateOpening = () => useAreaMutation((b: OpeningRequest) => openingsApi.create(b));
export const useUpdateOpening = (id: UUID) => useAreaMutation((b: OpeningRequest) => openingsApi.update(id, b));
export const useOpeningAction = (id: UUID) =>
  useAreaMutation((a: { action: 'open' | 'hold' | 'close'; status?: string }) =>
    a.action === 'open' ? openingsApi.open(id) : a.action === 'hold' ? openingsApi.hold(id) : openingsApi.close(id, a.status ?? 'CLOSED'),
  );
export const useAddPosting = (openingId: UUID) => useAreaMutation((b: PostingRequest) => openingsApi.addPosting(openingId, b));
export const usePublishPosting = () =>
  useAreaMutation((a: { postingId: UUID; acknowledgeWarnings?: boolean; url?: string | null }) =>
    openingsApi.publish(a.postingId, { acknowledgeWarnings: a.acknowledgeWarnings, url: a.url }),
  );
export const useUnpublishPosting = () => useAreaMutation((postingId: UUID) => openingsApi.unpublish(postingId));
export const useImportApplications = () => useAreaMutation((postingId: UUID) => openingsApi.importApplications(postingId));

// reports
export const useAgeingReport = (p: { legalEntityId?: UUID; includeClosed?: boolean }) =>
  useQuery({ queryKey: planningKeys.ageing(p), queryFn: () => reportsApi.ageing(p) });
export const usePlanVsActual = (p: { legalEntityId?: UUID; date?: string }) =>
  useQuery({
    queryKey: planningKeys.planVsActual(p),
    queryFn: () => reportsApi.planVsActual(p),
    enabled: !!p.legalEntityId,
    retry: false,
  });
