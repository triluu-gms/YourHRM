import { type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import { platformHttp as http } from '../../console/session';

/** Legal parameter packs, operator side (P10, US-SAAS-030/031/032/036): `PlatformLegalPacksController`, `PlatformPackSeedController`. */

export type ValueType = 'SCALAR' | 'TABLE' | 'MAP' | 'CALENDAR_TEMPLATE';
export type ScalarType = 'NUMBER' | 'INT' | 'MONEY' | 'RATE' | 'BOOL' | 'TEXT' | 'DATE';
export type OverrideRule = 'NONE' | 'ANY' | 'FLOOR' | 'CAP';
export type OverrideLevel = 'TENANT' | 'LEGAL_ENTITY' | 'LOCATION';
export type PackStatus = 'DRAFT' | 'IN_TEST' | 'APPROVED' | 'PUBLISHED' | 'SUPERSEDED' | string;

export const VALUE_TYPES: ValueType[] = ['SCALAR', 'TABLE', 'MAP', 'CALENDAR_TEMPLATE'];
export const SCALAR_TYPES: ScalarType[] = ['NUMBER', 'INT', 'MONEY', 'RATE', 'BOOL', 'TEXT', 'DATE'];
export const OVERRIDE_RULES: OverrideRule[] = ['NONE', 'ANY', 'FLOOR', 'CAP'];
export const OVERRIDE_LEVELS: OverrideLevel[] = ['TENANT', 'LEGAL_ENTITY', 'LOCATION'];
/** The bundled initial VN pack (US-SAAS-036). */
export const INITIAL_SEED = 'vn-initial-2026';

/** `domain.legal.ParamDefinition`. */
export interface ParamDefinition {
  key: string;
  domainCode: string;
  valueType: ValueType;
  scalarType?: ScalarType | null;
  unit?: string | null;
  overrideRule: OverrideRule;
  overrideScope?: OverrideLevel | null;
  descriptionVi: string;
  descriptionEn: string;
}

/** `PackAuthoringService.NewDefinition`. */
export interface NewDefinition {
  key: string;
  domainCode: string;
  valueType: ValueType;
  scalarType?: ScalarType | null;
  unit?: string | null;
  overrideRule?: OverrideRule | null;
  overrideScope?: OverrideLevel | null;
  descriptionVi: string;
  descriptionEn: string;
}

/** `PackAuthoringStore.ValueRow`: `validTo` exclusive, null = open-ended. */
export interface PackValue {
  id: UUID;
  key: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  value: unknown;
  legalRef: string;
  note?: string | null;
  rows?: Record<string, unknown> | null;
}

/** `PackAuthoringService.PackView`; `values` is null in the list. */
export interface PackView {
  id: UUID;
  packCode: string;
  version: number;
  title: string;
  status: PackStatus;
  legalReferences: unknown;
  supersedesPackId?: UUID | null;
  testSuiteRef?: string | null;
  createdBy: UUID;
  approvedBy?: UUID | null;
  publishedAt?: ISOInstant | null;
  contentSha256?: string | null;
  values?: PackValue[] | null;
}

/** One legal document a pack or template implements: `{"doc":"74/2024/ND-CP","issued":"2024-06-30"}`. */
export interface LegalReference {
  doc: string;
  issued?: ISODate;
}

/** The legal references as stored (a JSON array), shown as "doc (dd/MM/yyyy)". */
export function legalReferenceList(refs: unknown): LegalReference[] {
  return Array.isArray(refs) ? refs.filter((r): r is LegalReference => !!r && typeof r === 'object' && 'doc' in r) : [];
}

/** `PackAuthoringService.CreatePack`. */
export interface CreatePack {
  title: string;
  legalReferences: LegalReference[];
  copyFromCurrent?: boolean;
}

/** `PackAuthoringService.NewValue`. */
export interface NewValue {
  key: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  value?: unknown;
  rows?: Record<string, unknown> | null;
  legalRef: string;
  note?: string | null;
}

/** `OverrideBounds.Violation`. */
export interface Violation {
  key: string;
  statutoryFrom: ISODate;
  statutory: number;
  override: number;
  rule: OverrideRule;
}

/** `PackAuthoringService.OverrideConflict`: a tenant's active FLOOR/CAP override the new statute breaks. */
export interface OverrideConflict {
  tenantId: UUID;
  overrideSetId: UUID;
  overrideVersion: number;
  key: string;
  legalEntityId?: UUID | null;
  locationId?: UUID | null;
  validFrom: ISODate;
  violation: Violation;
}

/** `PackAuthoringService.PublishResult`. */
export interface PublishResult {
  pack: PackView;
  changedKeys: string[];
  effectiveDate?: ISODate | null;
  overrideConflicts: OverrideConflict[];
}

/** `PackSeedService.LoadReport`. */
export interface LoadReport {
  packId: UUID;
  seed: string;
  definedKeys: string[];
  existingKeys: string[];
  conflictingKeys: string[];
  valuesAdded: number;
  skippedValues: string[];
}

const BASE = '/platform/legal-packs';

export const legalPacksApi = {
  list: () => http.get<PackView[]>(BASE),
  get: (id: UUID) => http.get<PackView>(`${BASE}/${id}`),
  definitions: () => http.get<ParamDefinition[]>(`${BASE}/definitions`),
  define: (body: NewDefinition) => http.post<ParamDefinition>(`${BASE}/definitions`, body),
  create: (body: CreatePack) => http.post<PackView>(BASE, body),
  addValue: (id: UUID, body: NewValue) => http.post<PackView>(`${BASE}/${id}/values`, body),
  deleteValue: (id: UUID, valueId: UUID) => http.delete<PackView>(`${BASE}/${id}/values/${valueId}`),
  submitForTest: (id: UUID, testSuiteRef: string) => http.post<PackView>(`${BASE}/${id}/submit-test`, { testSuiteRef }),
  returnToDraft: (id: UUID) => http.post<PackView>(`${BASE}/${id}/return-to-draft`),
  approve: (id: UUID) => http.post<PackView>(`${BASE}/${id}/approve`),
  publish: (id: UUID) => http.post<PublishResult>(`${BASE}/${id}/publish`),
  seedBundled: (id: UUID, seed: string) => http.post<LoadReport>(`${BASE}/${id}/seed`, undefined, { params: { seed } }),
};

// ------------------------------------------------------------------------------------------------ diff

export type DiffKind = 'ADDED' | 'REMOVED' | 'CHANGED';

export interface DiffLine {
  kind: DiffKind;
  key: string;
  validFrom: ISODate;
  before?: PackValue;
  after?: PackValue;
}

const same = (a: PackValue, b: PackValue) =>
  (a.validTo ?? null) === (b.validTo ?? null) &&
  JSON.stringify(a.value) === JSON.stringify(b.value) &&
  JSON.stringify(a.rows ?? {}) === JSON.stringify(b.rows ?? {}) &&
  a.legalRef === b.legalRef;

/**
 * Value-by-value difference of two packs (the backend has no diff endpoint on the operator side): lines are matched
 * on key + validFrom; a different end, value, rows or legal reference is a change.
 */
export function diffPacks(before: PackValue[], after: PackValue[]): DiffLine[] {
  const id = (v: PackValue) => `${v.key}@${v.validFrom}`;
  const old = new Map(before.map((v) => [id(v), v]));
  const out: DiffLine[] = [];
  for (const v of after) {
    const o = old.get(id(v));
    if (!o) out.push({ kind: 'ADDED', key: v.key, validFrom: v.validFrom, after: v });
    else if (!same(o, v)) out.push({ kind: 'CHANGED', key: v.key, validFrom: v.validFrom, before: o, after: v });
    old.delete(id(v));
  }
  for (const o of old.values()) out.push({ kind: 'REMOVED', key: o.key, validFrom: o.validFrom, before: o });
  return out.sort((a, b) => a.key.localeCompare(b.key) || a.validFrom.localeCompare(b.validFrom));
}

/** Short display of a value: scalars as is, structures as compact JSON. */
export function showValue(v: PackValue | undefined): string {
  if (!v) return '—';
  const rows = v.rows && Object.keys(v.rows).length > 0 ? v.rows : null;
  const value = rows ?? v.value;
  if (value === null || value === undefined) return '—';
  return typeof value === 'object' ? JSON.stringify(value) : String(value);
}
