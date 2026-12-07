import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import type { RunUsage } from '../../common';

// ------------------------------------------------------------------------------------------------ formulas

export const RESULT_TYPES = ['DECIMAL', 'INTEGER', 'BOOLEAN', 'DATE', 'TEXT'] as const;
export type ResultType = (typeof RESULT_TYPES)[number];

/** Same rule as components (`salary_component_code_ck`). */
export const CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,39}$/;

/** `FormulaService.FormulaView`. */
export interface Formula {
  id: UUID;
  code: string;
  name: string;
  resultType: ResultType;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
}

/** A positioned compile error (1-based line / column), with vi/en messages. */
export interface Diagnostic {
  code: string;
  category: string;
  line: number;
  column: number;
  length: number;
  messageVi: string;
  messageEn: string;
}

/** `FormulaService.VersionView`; `validTo` is exclusive. */
export interface FormulaVersion {
  id: UUID;
  formulaId: UUID;
  versionNo: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  expression: string;
  expressionSha256: string;
  languageVersion: string;
  dependencies: string[];
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED';
  publishedAt?: ISOInstant | null;
  publishedBy?: UUID | null;
  version: number;
  diagnostics: Diagnostic[];
  usedBy: RunUsage[];
}

export interface FormulaDetail {
  formula: Formula;
  versions: FormulaVersion[];
}

export interface Validation {
  ok: boolean;
  type?: string | null;
  dependencies: string[];
  errors: Diagnostic[];
}

/** `FormulaAuthoringService.Catalogue`: what a formula may reference on a date. */
export interface FormulaCatalogue {
  languageVersion: string;
  asOf: ISODate;
  bareCodes: boolean;
  functions: { name: string; signature: string; descriptionVi: string; descriptionEn: string; example?: string | null; since?: string | null }[];
  components: { code: string; nameVi: string; nameEn?: string | null; type: string; status: string }[];
  params: { key: string; type: string }[];
  attendance: string[];
  employeeAttributes: { code: string; type: string; required: boolean; labelVi: string; labelEn: string }[];
  ytd: string[];
  tables: { code: string; name: string; function: string; source: string; keyTypes: string[]; valueType: string }[];
}

export interface FormulaBody {
  code?: string | null;
  name: string;
  resultType: ResultType;
  status?: string | null;
  version?: number | null;
}

export interface FormulaVersionBody {
  validFrom: ISODate;
  validTo?: ISODate | null;
  expression: string;
  version?: number | null;
}

const F = '/payroll/formulas';

export const formulasApi = {
  list: (status?: string) => http.get<Formula[]>(F, { params: { status } }),
  get: (id: UUID) => http.get<FormulaDetail>(`${F}/${id}`),
  create: (body: FormulaBody) => http.post<Formula>(F, body),
  update: (id: UUID, body: FormulaBody) => http.put<Formula>(`${F}/${id}`, body),
  createVersion: (id: UUID, body: FormulaVersionBody) => http.post<FormulaVersion>(`${F}/${id}/versions`, body),
  updateVersion: (id: UUID, versionId: UUID, body: FormulaVersionBody) =>
    http.put<FormulaVersion>(`${F}/${id}/versions/${versionId}`, body),
  deleteVersion: (id: UUID, versionId: UUID, version: number) =>
    http.delete<void>(`${F}/${id}/versions/${versionId}`, { params: { version } }),
  publish: (id: UUID, versionId: UUID, version: number, closeOpenEnded: boolean) =>
    http.post<{ published: FormulaVersion; ended?: FormulaVersion | null }>(`${F}/${id}/versions/${versionId}/publish`, {
      version,
      closeOpenEnded,
    }),
  retire: (id: UUID, versionId: UUID, version: number) =>
    http.post<FormulaVersion>(`${F}/${id}/versions/${versionId}/retire`, { version }),
  validate: (body: { expression: string; resultType?: string | null; asOf: ISODate }) =>
    http.post<Validation>(`${F}/validate`, body),
  catalogue: (asOf: ISODate, prefix?: string) => http.get<FormulaCatalogue>(`${F}/catalogue`, { params: { asOf, prefix } }),
};

// ------------------------------------------------------------------------------------------------ lookup tables

export const TABLE_KINDS = ['KEYED', 'BANDS'] as const;
export type TableKind = (typeof TABLE_KINDS)[number];
export const KEY_TYPES = ['TEXT', 'INTEGER', 'DECIMAL'] as const;
export const VALUE_TYPES = ['DECIMAL', 'INTEGER', 'TEXT', 'BOOLEAN'] as const;

/** `LookupTableService.TableView`. */
export interface LookupTable {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  kind: TableKind;
  keyTypes: string[];
  valueType: string;
  referenceKind?: string | null;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
}

/** KEYED rows: `keys` + `value`; BANDS rows: `[from, to)` + `rate` and/or `fixed`. */
export interface LookupRow {
  rowNo?: number;
  keys?: string[] | null;
  value?: string | number | boolean | null;
  from?: number | null;
  to?: number | null;
  rate?: number | null;
  fixed?: number | null;
}

export interface LookupVersion {
  id: UUID;
  tableId: UUID;
  versionNo: number;
  validFrom: ISODate;
  validTo?: ISODate | null;
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED';
  rowCount: number;
  rowsSha256?: string | null;
  publishedAt?: ISOInstant | null;
  version: number;
  rows: LookupRow[];
  usedBy: RunUsage[];
}

export interface LookupTableDetail {
  table: LookupTable;
  versions: LookupVersion[];
}

export interface TableBody {
  code?: string | null;
  nameVi: string;
  nameEn?: string | null;
  kind: TableKind;
  keyTypes: string[];
  valueType: string;
  status?: string | null;
  version?: number | null;
}

export interface RowBody {
  keys?: string[] | null;
  value?: string | null;
  from?: number | null;
  to?: number | null;
  rate?: number | null;
  fixed?: number | null;
}

export interface LookupVersionBody {
  validFrom: ISODate;
  validTo?: ISODate | null;
  rows?: RowBody[] | null;
  copyFromVersionId?: UUID | null;
  version?: number | null;
}

const L = '/payroll/lookup-tables';

export const lookupTablesApi = {
  list: (status?: string) => http.get<LookupTable[]>(L, { params: { status } }),
  get: (id: UUID) => http.get<LookupTableDetail>(`${L}/${id}`),
  create: (body: TableBody) => http.post<LookupTable>(L, body),
  update: (id: UUID, body: TableBody) => http.put<LookupTable>(`${L}/${id}`, body),
  createVersion: (id: UUID, body: LookupVersionBody) => http.post<LookupVersion>(`${L}/${id}/versions`, body),
  updateVersion: (id: UUID, versionId: UUID, body: LookupVersionBody) =>
    http.put<LookupVersion>(`${L}/${id}/versions/${versionId}`, body),
  deleteVersion: (id: UUID, versionId: UUID, version: number) =>
    http.delete<void>(`${L}/${id}/versions/${versionId}`, { params: { version } }),
  publish: (id: UUID, versionId: UUID, version: number, closeOpenEnded: boolean) =>
    http.post<{ published: LookupVersion; ended?: LookupVersion | null }>(`${L}/${id}/versions/${versionId}/publish`, {
      version,
      closeOpenEnded,
    }),
  retire: (id: UUID, versionId: UUID, version: number) =>
    http.post<LookupVersion>(`${L}/${id}/versions/${versionId}/retire`, { version }),
};

// ------------------------------------------------------------------------------------------------ legal values

/** `RunConfigSnapshotService.LegalValuesView`: the legal parameters a run would read for `[from, to]`. */
export interface LegalValues {
  legalEntityId: UUID;
  from: ISODate;
  to: ISODate;
  packId: UUID;
  packVersion: number;
  keys: string[];
  missing: string[];
  midPeriodChanges: string[];
  overridden: string[];
  values: Record<string, unknown>;
}

export const legalValuesApi = {
  preview: (params: { legalEntityId: UUID; from: ISODate; to: ISODate; key?: string[] }) =>
    http.get<LegalValues>('/payroll/legal-values', { params: { ...params } }),
};
