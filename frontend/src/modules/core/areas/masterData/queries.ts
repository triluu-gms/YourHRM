import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import type { ISODate } from '@/shared/api';
import {
  exchangeRatesApi,
  masterDataApi,
  releaseNoticesApi,
  type AdminUnitLevel,
  type CreateRateRequest,
  type RateFilter,
  type UpdateRateRequest,
} from './api';

/** Reference data changes only with a back-office release, so it is cached for the session. */
const STALE = 10 * 60_000;

export const masterDataKeys = {
  all: ['core', 'master-data'] as const,
  adminUnits: (parent: string | undefined, level: string | undefined, asOf: string | undefined) =>
    ['core', 'master-data', 'admin-units', { parent: parent ?? null, level: level ?? null, asOf: asOf ?? null }] as const,
  adminUnitSearch: (q: string, asOf: string | undefined) =>
    ['core', 'master-data', 'admin-units', 'search', { q, asOf: asOf ?? null }] as const,
  resolve: (code: string, asOf: string | undefined) =>
    ['core', 'master-data', 'admin-units', code, 'resolve', { asOf: asOf ?? null }] as const,
  codeLists: ['core', 'master-data', 'code-lists'] as const,
  codeValues: (listCode: string, q: string, includeInactive: boolean) =>
    ['core', 'master-data', 'code-lists', listCode, 'values', { q, includeInactive }] as const,
  countries: (q: string) => ['core', 'master-data', 'countries', { q }] as const,
  currencies: ['core', 'master-data', 'currencies'] as const,
  banks: (q: string, includeInactive: boolean) => ['core', 'master-data', 'banks', { q, includeInactive }] as const,
  branches: (bankCode: string, q: string) => ['core', 'master-data', 'banks', bankCode, 'branches', { q }] as const,
  releases: ['core', 'master-data', 'releases'] as const,
};

export function useAdminUnits(parent: string | undefined, level: AdminUnitLevel | undefined, asOf?: ISODate) {
  return useQuery({
    queryKey: masterDataKeys.adminUnits(parent, level, asOf),
    queryFn: () => masterDataApi.adminUnits({ parent, level, asOf }),
    staleTime: STALE,
  });
}

/** Runs from the first character; the backend caps the result at 100. */
export function useAdminUnitSearch(q: string, asOf?: ISODate) {
  const term = q.trim();
  return useQuery({
    queryKey: masterDataKeys.adminUnitSearch(term, asOf),
    queryFn: () => masterDataApi.searchAdminUnits(term, { asOf, limit: 50 }),
    enabled: term.length > 0,
    staleTime: STALE,
  });
}

/** Old → new resolution of one unit (BR-CORE-081); only runs once a code is picked. */
export function useResolveAdminUnit(code: string | undefined, asOf?: ISODate) {
  return useQuery({
    queryKey: masterDataKeys.resolve(code ?? '', asOf),
    queryFn: () => masterDataApi.resolveAdminUnit(code!, asOf),
    enabled: !!code,
  });
}

export function useCodeLists() {
  return useQuery({ queryKey: masterDataKeys.codeLists, queryFn: masterDataApi.codeLists, staleTime: STALE });
}

export function useCodeValues(listCode: string | undefined, q: string, includeInactive: boolean) {
  return useQuery({
    queryKey: masterDataKeys.codeValues(listCode ?? '', q, includeInactive),
    queryFn: () => masterDataApi.codeValues(listCode!, { q: q || undefined, includeInactive }),
    enabled: !!listCode,
    staleTime: STALE,
  });
}

export function useCountries(q: string) {
  return useQuery({
    queryKey: masterDataKeys.countries(q),
    queryFn: () => masterDataApi.countries(q || undefined),
    staleTime: STALE,
  });
}

export function useCurrencies() {
  return useQuery({ queryKey: masterDataKeys.currencies, queryFn: masterDataApi.currencies, staleTime: STALE });
}

export function useBanks(q: string, includeInactive: boolean) {
  return useQuery({
    queryKey: masterDataKeys.banks(q, includeInactive),
    queryFn: () => masterDataApi.banks(q || undefined, includeInactive),
    staleTime: STALE,
  });
}

export function useBankBranches(bankCode: string | undefined, q: string) {
  return useQuery({
    queryKey: masterDataKeys.branches(bankCode ?? '', q),
    queryFn: () => masterDataApi.branches(bankCode!, q || undefined, true),
    enabled: !!bankCode,
    staleTime: STALE,
  });
}

export function useMasterDataReleases() {
  return useQuery({ queryKey: masterDataKeys.releases, queryFn: masterDataApi.releases, staleTime: STALE });
}

// ------------------------------------------------------------------------------------------------ release notices

export const releaseNoticeKeys = {
  all: ['core', 'master-data-releases'] as const,
  list: ['core', 'master-data-releases', 'list'] as const,
  detail: (releaseNo: string) => ['core', 'master-data-releases', 'detail', releaseNo] as const,
};

export function useReleaseNotices() {
  return useQuery({ queryKey: releaseNoticeKeys.list, queryFn: () => releaseNoticesApi.list(50) });
}

export function useReleaseNotice(releaseNo: string) {
  return useQuery({ queryKey: releaseNoticeKeys.detail(releaseNo), queryFn: () => releaseNoticesApi.get(releaseNo) });
}

export function useAcknowledgeRelease() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: (releaseNo: number | string) => releaseNoticesApi.acknowledge(releaseNo),
    onSuccess: () => void qc.invalidateQueries({ queryKey: releaseNoticeKeys.all }),
  });
}

// ------------------------------------------------------------------------------------------------ exchange rates

export const exchangeRateKeys = {
  all: ['core', 'exchange-rates'] as const,
  list: (filter: RateFilter) => ['core', 'exchange-rates', 'list', filter] as const,
};

export function useExchangeRates(filter: RateFilter) {
  return useQuery({
    queryKey: exchangeRateKeys.list(filter),
    queryFn: () => exchangeRatesApi.list(filter),
    placeholderData: keepPreviousData,
  });
}

/** A mutation-like lookup: run when the user asks, the answer (or 404/422 problem) is shown under the box. */
export function useRateAsOf() {
  return useMutation({
    mutationFn: (params: { from: string; to: string; rateType: string; date: string; maxAgeDays?: number }) =>
      exchangeRatesApi.asOf(params),
  });
}

function useRateMutation<V, R>(fn: (v: V) => Promise<R>) {
  const qc = useQueryClient();
  return useMutation({ mutationFn: fn, onSuccess: () => void qc.invalidateQueries({ queryKey: exchangeRateKeys.all }) });
}

export function useCreateRate() {
  return useRateMutation((body: CreateRateRequest) => exchangeRatesApi.create(body));
}

export function useUpdateRate() {
  return useRateMutation(({ id, body }: { id: string; body: UpdateRateRequest }) => exchangeRatesApi.update(id, body));
}

export function useDeleteRate() {
  return useRateMutation((id: string) => exchangeRatesApi.remove(id));
}
