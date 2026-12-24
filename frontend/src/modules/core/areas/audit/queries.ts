import { keepPreviousData, useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import dayjs from 'dayjs';
import { saveBlob, type ISODate, type ISOInstant } from '@/shared/api';
import { DISPLAY_TIME_ZONE } from '@/shared/i18n';
import {
  auditApi,
  auditRetentionApi,
  chainApi,
  type AuditFilter,
  type ExportFormat,
  type QueryParams,
} from './api';

export const auditKeys = {
  all: ['core', 'audit'] as const,
  search: (filter: AuditFilter, page: number, size: number) => ['core', 'audit', 'events', filter, page, size] as const,
  facets: (from?: ISOInstant, to?: ISOInstant) => ['core', 'audit', 'facets', from, to] as const,
  reportForm: ['core', 'audit', 'report-form'] as const,
};

/** Start of a business date in Asia/Ho_Chi_Minh as an instant. */
export function startOfDay(date: ISODate): ISOInstant {
  return dayjs.tz(date, DISPLAY_TIME_ZONE).startOf('day').toISOString();
}

/** End (exclusive) of an inclusive business date: the start of the next day. */
export function endOfDay(date: ISODate): ISOInstant {
  return dayjs.tz(date, DISPLAY_TIME_ZONE).startOf('day').add(1, 'day').toISOString();
}

/** The screen filter as the query of `GET /core/audit/events` (instants; empty values dropped). */
export function searchParams(f: AuditFilter): QueryParams {
  const out: QueryParams = {};
  if (f.from) out.from = startOfDay(f.from);
  if (f.to) out.to = endOfDay(f.to);
  const rest: (keyof AuditFilter)[] = ['userId', 'module', 'objectType', 'objectId', 'action', 'channel', 'clientIp', 'correlationId'];
  for (const k of rest) {
    const v = f[k];
    if (typeof v === 'string' && v.trim() !== '') out[k] = v.trim();
  }
  if (f.security) out.security = true;
  return out;
}

/** The same filter as the parameters of the `core.audit_log` report (business dates as they are). */
export function exportParams(f: AuditFilter): Record<string, string | boolean> {
  const out: Record<string, string | boolean> = {};
  const keys: (keyof AuditFilter)[] = ['from', 'to', 'userId', 'module', 'objectType', 'objectId', 'action', 'channel', 'clientIp', 'correlationId'];
  for (const k of keys) {
    const v = f[k];
    if (typeof v === 'string' && v.trim() !== '') out[k] = v.trim();
  }
  if (f.security) out.security = true;
  return out;
}

export function useAuditSearch(filter: AuditFilter, page: number, size: number) {
  return useQuery({
    queryKey: auditKeys.search(filter, page, size),
    queryFn: () => auditApi.search({ ...searchParams(filter), page, size }),
    placeholderData: keepPreviousData,
  });
}

export function useAuditFacets(from?: ISODate, to?: ISODate) {
  const f = from ? startOfDay(from) : undefined;
  const t = to ? endOfDay(to) : undefined;
  return useQuery({ queryKey: auditKeys.facets(f, t), queryFn: () => auditApi.facets({ from: f, to: t }) });
}

/** The audit report's form in the SaaS catalogue; only asked when the user may export reports at all. */
export function useAuditReportForm(enabled: boolean) {
  return useQuery({ queryKey: auditKeys.reportForm, queryFn: auditApi.reportForm, enabled, retry: false });
}

export function useAuditExport() {
  return useMutation({
    mutationFn: async ({ filter, format, lang }: { filter: AuditFilter; format: ExportFormat; lang: 'vi' | 'en' }) => {
      const { blob, fileName } = await auditApi.export(exportParams(filter), format, lang);
      const name = fileName ?? `audit-log.${format}`;
      saveBlob(blob, name);
      return name;
    },
  });
}

// ------------------------------------------------------------------------------------------------ chain verification

export const chainKeys = {
  all: ['core', 'audit', 'chain'] as const,
  verifications: (intact?: boolean) => ['core', 'audit', 'chain', 'verifications', intact ?? null] as const,
  verification: (id: string) => ['core', 'audit', 'chain', 'verification', id] as const,
};

/** The latest 50 reports, optionally only the intact or only the broken ones. */
export function useVerifications(intact?: boolean) {
  return useQuery({
    queryKey: chainKeys.verifications(intact),
    queryFn: () => chainApi.verifications({ intact, limit: 50 }),
  });
}

export function useVerification(id: string) {
  return useQuery({ queryKey: chainKeys.verification(id), queryFn: () => chainApi.verification(id) });
}

/** Runs a verification now; the lists of reports are refetched afterwards. */
export function useVerifyChain() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: () => chainApi.verify(),
    onSuccess: () => void qc.invalidateQueries({ queryKey: chainKeys.all }),
  });
}

// ------------------------------------------------------------------------------------------------ audit retention

export const retentionKeys = {
  policies: ['core', 'audit', 'retention', 'policies'] as const,
  purges: ['core', 'audit', 'retention', 'purges'] as const,
};

export function useRetentionPolicies() {
  return useQuery({ queryKey: retentionKeys.policies, queryFn: auditRetentionApi.policies });
}

export function usePurgeLog() {
  return useQuery({ queryKey: retentionKeys.purges, queryFn: auditRetentionApi.purges });
}

export function useUpdateRetention() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ category, years }: { category: string; years: number }) =>
      auditRetentionApi.update(category, years),
    onSuccess: () => void qc.invalidateQueries({ queryKey: retentionKeys.policies }),
  });
}
