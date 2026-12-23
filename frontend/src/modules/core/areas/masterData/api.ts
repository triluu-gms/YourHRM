import { http, type ISODate, type ISOInstant } from '@/shared/api';

/*
 * Global master data (BR-CORE-080..082). Types mirror `MasterData` and the views of `MasterDataService` 1:1.
 * Every endpoint is read-only for tenants: releases are loaded by the SaaS back-office, so this area browses and
 * never writes. The employer area keeps a local copy of `AdminUnit` for its address pickers; keep them in step.
 */

export type AdminUnitLevel = 'PROVINCE' | 'DISTRICT' | 'COMMUNE' | string;

/** `MasterData.AdminUnit`; `DISTRICT` exists in pre-2025 data only (34-province reform, BR-CORE-080). */
export interface AdminUnit {
  code: string;
  level: AdminUnitLevel;
  nameVi: string;
  nameEn?: string | null;
  parentCode?: string | null;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
}

/** `MasterData.Resolution` (BR-CORE-081): CURRENT, MAPPED, AMBIGUOUS (a split) or UNKNOWN. */
export type ResolutionStatus = 'CURRENT' | 'MAPPED' | 'AMBIGUOUS' | 'UNKNOWN' | string;

export interface Resolution {
  inputCode: string;
  status: ResolutionStatus;
  candidates: AdminUnit[];
  note?: string | null;
}

/** `MasterDataService.FormattedAddress`: the unit with its ancestors, written in the OLD or NEW form. */
export interface FormattedAddress {
  code: string;
  form: 'OLD' | 'NEW' | string;
  text: string;
  path: AdminUnit[];
  resolution?: Resolution | null;
}

/** `MasterDataService.CodeListView`. */
export interface CodeList {
  listCode: string;
  nameVi: string;
  nameEn?: string | null;
  tenantExtensible: boolean;
  statutory: boolean;
  ownerModule?: string | null;
}

/** `MasterDataService.CodeValueView`; `tenantValue` marks a value this tenant added or overrode. */
export interface CodeValue {
  valueCode: string;
  labelVi?: string | null;
  labelEn?: string | null;
  sortOrder: number;
  attributes: Record<string, unknown>;
  active: boolean;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
  tenantValue: boolean;
}

/** `MasterDataService.CountryView`. */
export interface Country {
  code: string;
  iso3?: string | null;
  nameVi: string;
  nameEn?: string | null;
  nationalityVi?: string | null;
  nationalityEn?: string | null;
}

/** `MasterDataService.CurrencyView`. */
export interface Currency {
  code: string;
  nameVi: string;
  nameEn?: string | null;
  minorUnits: number;
}

/** `MasterDataService.BankView`; `bin` is the 6-digit Napas id used on bank files. */
export interface Bank {
  bankCode: string;
  bin?: string | null;
  swiftCode?: string | null;
  shortName?: string | null;
  nameVi: string;
  nameEn?: string | null;
  active: boolean;
}

/** `MasterDataService.BankBranchView`. */
export interface BankBranch {
  bankCode: string;
  branchCode: string;
  nameVi: string;
  provinceCode?: string | null;
  active: boolean;
}

/** `MasterDataService.ReleaseView`: what the back-office has loaded for this installation. */
export interface MasterDataRelease {
  releaseNo: number;
  title?: string | null;
  datasets: string[];
  itemCounts: Record<string, unknown>;
  effectiveDate?: ISODate | null;
  publishedAt?: ISOInstant | null;
  loadedAt?: ISOInstant | null;
}

const MD = '/core/master-data';

export const masterDataApi = {
  /** Provinces when `parent` is omitted, otherwise the children of that unit. */
  adminUnits: (params: { parent?: string; level?: AdminUnitLevel; asOf?: ISODate }) =>
    http.get<AdminUnit[]>(`${MD}/admin-units`, { params: { ...params } }),
  searchAdminUnits: (q: string, params: { level?: AdminUnitLevel; asOf?: ISODate; limit?: number } = {}) =>
    http.get<AdminUnit[]>(`${MD}/admin-units/search`, { params: { q, ...params } }),
  adminUnit: (code: string) => http.get<AdminUnit>(`${MD}/admin-units/${encodeURIComponent(code)}`),
  resolveAdminUnit: (code: string, asOf?: ISODate) =>
    http.get<Resolution>(`${MD}/admin-units/${encodeURIComponent(code)}/resolve`, { params: { asOf } }),
  address: (code: string, form: 'OLD' | 'NEW', asOf?: ISODate) =>
    http.get<FormattedAddress>(`${MD}/admin-units/${encodeURIComponent(code)}/address`, { params: { form, asOf } }),

  codeLists: () => http.get<CodeList[]>(`${MD}/code-lists`),
  codeValues: (listCode: string, params: { asOf?: ISODate; q?: string; includeInactive?: boolean } = {}) =>
    http.get<CodeValue[]>(`${MD}/code-lists/${encodeURIComponent(listCode)}/values`, { params: { ...params } }),

  countries: (q?: string) => http.get<Country[]>(`${MD}/countries`, { params: { q } }),
  currencies: () => http.get<Currency[]>(`${MD}/currencies`),
  banks: (q?: string, includeInactive = false) => http.get<Bank[]>(`${MD}/banks`, { params: { q, includeInactive } }),
  branches: (bankCode: string, q?: string, includeInactive = false) =>
    http.get<BankBranch[]>(`${MD}/banks/${encodeURIComponent(bankCode)}/branches`, { params: { q, includeInactive } }),
  releases: () => http.get<MasterDataRelease[]>(`${MD}/releases`),
};

// ------------------------------------------------------------------------------------------------ release notices

/** Datasets a master-data release can change (BR-CORE-087). */
export const RELEASE_DATASETS = ['COUNTRY', 'CURRENCY', 'ADMIN_UNIT', 'BANK', 'BANK_BRANCH', 'CODE_VALUE'] as const;
export type ReleaseDataset = (typeof RELEASE_DATASETS)[number];

export const CHANGE_TYPES = ['ADDED', 'CHANGED', 'RETIRED'] as const;
export type ChangeType = (typeof CHANGE_TYPES)[number];

/**
 * A release as this tenant was told about it: how many items changed, how many of the tenant's own records still
 * point to a retired value, and whether the tenant has acknowledged it.
 */
export interface ReleaseNotice {
  releaseNo: number;
  title?: string | null;
  datasets: string[];
  effectiveDate?: ISODate | null;
  publishedAt?: ISOInstant | null;
  changeCounts: Partial<Record<ChangeType, number>>;
  retiredReferenceCount: number | null;
  notifiedAt?: ISOInstant | null;
  acknowledgedAt?: ISOInstant | null;
}

export interface ReleaseChange {
  dataset: string;
  itemCode: string;
  changeType: ChangeType | string;
  label?: string | null;
  replacedBy?: string | null;
}

/** A tenant record that still references a value the release retired. */
export interface RetiredReference {
  module: string;
  entity: string;
  recordId: string;
  label?: string | null;
  dataset: string;
  code: string;
  replacedBy?: string | null;
}

export interface ReleaseNoticeDetail {
  release: ReleaseNotice;
  changes: ReleaseChange[];
  retiredReferences: RetiredReference[];
}

/** An unacknowledged release with records still on retired values needs the administrator's attention. */
export function needsAttention(r: ReleaseNotice): boolean {
  return !r.acknowledgedAt && (r.retiredReferenceCount ?? 0) > 0;
}

export const releaseNoticesApi = {
  list: (limit = 50) => http.get<ReleaseNotice[]>('/core/master-data-releases', { params: { limit } }),
  get: (releaseNo: number | string) => http.get<ReleaseNoticeDetail>(`/core/master-data-releases/${releaseNo}`),
  acknowledge: (releaseNo: number | string) =>
    http.post<ReleaseNotice>(`/core/master-data-releases/${releaseNo}/acknowledge`),
};

// ------------------------------------------------------------------------------------------------ exchange rates

export const RATE_TYPES = ['SBV_CENTRAL', 'BANK_BUY', 'BANK_SELL', 'BANK_TRANSFER'] as const;
export type RateType = (typeof RATE_TYPES)[number];

/** An exchange rate; `tenantRate = false` is a platform reference rate, read-only for the tenant (BR-CORE-088). */
export interface ExchangeRate {
  id: string;
  fromCurrency: string;
  toCurrency: string;
  rateType: RateType | string;
  rateDate: ISODate;
  rate: number;
  source?: string | null;
  note?: string | null;
  tenantRate: boolean;
  updatedAt?: ISOInstant | null;
}

/** The rate that applies on a date: the latest on or before it, the tenant's own winning over the reference rate. */
export interface RateAsOf {
  fromCurrency: string;
  toCurrency: string;
  rateType: string;
  rateDate: ISODate;
  rate: number;
  source?: string | null;
  tenantOverride: boolean;
}

export interface RateFilter {
  from?: string;
  to?: string;
  rateType?: string;
  dateFrom?: ISODate;
  dateTo?: ISODate;
  tenantOnly?: boolean;
}

export interface CreateRateRequest {
  fromCurrency: string;
  toCurrency: string;
  rateType: string;
  rateDate: ISODate;
  rate: number;
  source?: string | null;
  note?: string | null;
}

export interface UpdateRateRequest {
  rate: number;
  source?: string | null;
  note?: string | null;
}

/** The import type of the Excel exchange-rate import in the import engine. */
export const EXCHANGE_RATE_IMPORT_TYPE = 'CORE_EXCHANGE_RATE';

/** A rate with up to 8 decimals, Vietnamese grouping (24.350,5). */
export function formatRateValue(rate: number | null | undefined): string {
  if (rate === null || rate === undefined) return '';
  return new Intl.NumberFormat('vi-VN', { maximumFractionDigits: 8 }).format(rate);
}

export const exchangeRatesApi = {
  list: (filter: RateFilter) =>
    http.get<ExchangeRate[]>('/core/exchange-rates', { params: { ...filter, limit: 200 } }),
  asOf: (params: { from: string; to: string; rateType: string; date: ISODate; maxAgeDays?: number }) =>
    http.get<RateAsOf>('/core/exchange-rates/as-of', { params: { ...params } }),
  create: (body: CreateRateRequest) => http.post<ExchangeRate>('/core/exchange-rates', body),
  update: (id: string, body: UpdateRateRequest) => http.put<ExchangeRate>(`/core/exchange-rates/${id}`, body),
  remove: (id: string) => http.delete(`/core/exchange-rates/${id}`),
};
