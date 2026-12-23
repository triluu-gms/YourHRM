import { useMutation, useQuery, useQueryClient } from '@tanstack/react-query';
import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

// Dev3 core-p2: tenant code lists (BR-CORE-083), custom fields (BR-CORE-086), configuration transfer (NFR-CORE-013).

// ------------------------------------------------------------------------------------------------ code lists

/** `TenantCodeListService.ListView`; origin VENDOR (platform list) or TENANT (`T_…`). */
export interface CodeListView {
  listCode: string;
  nameVi: string;
  nameEn: string;
  description?: string | null;
  origin: 'VENDOR' | 'TENANT';
  tenantExtensible: boolean;
  statutory: boolean;
  active: boolean;
  version?: number | null;
}

/** `TenantCodeListService.ValueView`; OVERRIDE = a tenant row shadowing a vendor value (e.g. switched off). */
export interface CodeValueView {
  id: UUID;
  valueCode: string;
  labelVi: string;
  labelEn: string;
  sortOrder: number;
  attributes?: Record<string, unknown> | null;
  active: boolean;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
  origin: 'VENDOR' | 'TENANT' | 'OVERRIDE';
  version: number;
}

export interface CodeListInput {
  listCode?: string;
  nameVi: string;
  nameEn: string;
  description?: string | null;
  active?: boolean;
}

export interface CodeValueInput {
  valueCode?: string;
  labelVi: string;
  labelEn: string;
  sortOrder?: number;
  active?: boolean;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
  version?: number;
}

/** `^T_[A-Z0-9_]{1,60}$` (tenant_code_list_code_ck): tenant lists never collide with vendor list codes. */
export const TENANT_LIST_CODE = /^T_[A-Z0-9_]{1,60}$/;

/** What the tenant may do with the values of a list (same rules as `TenantCodeListService.addValue`). */
export function valueAddBlocker(l: Pick<CodeListView, 'origin' | 'statutory' | 'tenantExtensible'>): 'statutory' | 'not-extensible' | null {
  if (l.origin === 'TENANT') return null;
  if (l.statutory) return 'statutory';
  if (!l.tenantExtensible) return 'not-extensible';
  return null;
}

const A = '/core/code-list-admin';
export const codeListsApi = {
  lists: () => http.get<CodeListView[]>(A),
  createList: (b: CodeListInput) => http.post<CodeListView>(A, b),
  updateList: (code: string, b: CodeListInput) => http.put<CodeListView>(`${A}/${code}`, b),
  values: (code: string) => http.get<CodeValueView[]>(`${A}/${code}/values`),
  addValue: (code: string, b: CodeValueInput) => http.post<CodeValueView>(`${A}/${code}/values`, b),
  updateValue: (code: string, value: string, b: CodeValueInput) => http.put<CodeValueView>(`${A}/${code}/values/${value}`, b),
  deactivateVendor: (code: string, value: string) => http.post<CodeValueView>(`${A}/${code}/values/${value}/deactivate`),
  restoreVendor: (code: string, value: string) => http.delete<CodeValueView>(`${A}/${code}/values/${value}/override`),
};

// ------------------------------------------------------------------------------------------------ custom fields

export const CUSTOM_FIELD_TYPES = ['TEXT', 'NUMBER', 'DATE', 'BOOL', 'CODE'] as const;
export const PII_CLASSES = ['P0', 'P1', 'P2', 'P3'] as const;
export const MASK_STYLES = ['FULL', 'LAST4', 'NONE'] as const;

/** `CustomFieldService.TargetView`. */
export interface CustomFieldTarget {
  schema: string;
  table: string;
  labelVi: string;
  labelEn: string;
  viewPermission: string;
  editPermission: string;
  /** CORE-P2-12: set for records tied to one person (P3 values under that person's key); null = organisation record. */
  subjectType?: string | null;
}

/** `CustomFieldService.Definition`. */
export interface CustomFieldDefinition {
  id: UUID;
  targetSchema: string;
  targetTable: string;
  code: string;
  labelVi: string;
  labelEn: string;
  helpVi?: string | null;
  helpEn?: string | null;
  dataType: (typeof CUSTOM_FIELD_TYPES)[number];
  codeListCode?: string | null;
  validation?: Record<string, unknown> | null;
  required: boolean;
  piiClass: (typeof PII_CLASSES)[number];
  viewPermission?: string | null;
  editPermission?: string | null;
  maskStyle?: (typeof MASK_STYLES)[number] | null;
  exportable: boolean;
  reportable: boolean;
  sortOrder: number;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
}

export type CustomFieldInput = Partial<Omit<CustomFieldDefinition, 'id'>>;

/** Client-side mirror of the definition rules the server enforces for personal data (P2/P3). */
export function customFieldProblems(f: CustomFieldInput): string[] {
  const out: string[] = [];
  if (f.dataType === 'CODE' && !f.codeListCode) out.push('code-list-required');
  if ((f.piiClass === 'P2' || f.piiClass === 'P3') && !f.viewPermission) out.push('view-permission-required');
  if (f.piiClass === 'P3' && f.reportable) out.push('p3-not-reportable');
  if (f.piiClass === 'P3' && f.dataType === 'CODE') out.push('p3-code');
  if (f.piiClass === 'P3' && (!f.maskStyle || f.maskStyle === 'NONE')) out.push('mask-required');
  return out;
}

export const customFieldsApi = {
  targets: () => http.get<CustomFieldTarget[]>('/core/custom-fields/targets'),
  list: () => http.get<CustomFieldDefinition[]>('/core/custom-fields', { params: { includeInactive: true } }),
  create: (b: CustomFieldInput) => http.post<CustomFieldDefinition>('/core/custom-fields', b),
  update: (id: UUID, b: CustomFieldInput) => http.put<CustomFieldDefinition>(`/core/custom-fields/${id}`, b),
};

// ------------------------------------------------------------------------------------------------ config transfer

export const CONFIG_SECTIONS = [
  'ROLES',
  'SOD_RULES',
  'NOTIFICATION_TEMPLATES',
  'SETTINGS',
  'SEQUENCES',
  'CODE_LISTS',
  'CUSTOM_FIELDS',
  'WORKFLOW_DEFINITIONS',
] as const;
export type ConfigSection = (typeof CONFIG_SECTIONS)[number];

export interface ConfigBundle {
  format: string;
  formatVersion: number;
  exportedAt?: ISOInstant;
  sourceEnv?: string | null;
  sha256?: string;
  sections: Partial<Record<ConfigSection, unknown[]>>;
}

export type PlanAction = 'CREATE' | 'UPDATE' | 'UNCHANGED' | 'SKIPPED' | 'ERROR';

/** `ConfigTransferService.ImportResult`. */
export interface ImportResult {
  transferId: UUID;
  dryRun: boolean;
  applied: boolean;
  bundleSha256: string;
  summary: Record<string, Partial<Record<PlanAction, number>>>;
  items: { section: ConfigSection; key: string; action: PlanAction; message?: string | null }[];
}

export interface TransferHistoryItem {
  id: UUID;
  direction: 'EXPORT' | 'IMPORT';
  sections: ConfigSection[];
  sourceEnv?: string | null;
  bundleSha256: string;
  dryRun: boolean;
  summary?: ImportResult['summary'] | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
}

/** Parses an uploaded bundle; null when it is not a Core configuration bundle. */
export function parseBundle(text: string): ConfigBundle | null {
  try {
    const b = JSON.parse(text) as ConfigBundle;
    return b && b.format === 'yourhrm.core.config' && typeof b.sections === 'object' ? b : null;
  } catch {
    return null;
  }
}

/** Whether a plan can be applied: something to do and no errors. */
export function canApply(r: Pick<ImportResult, 'items'>): boolean {
  return !r.items.some((i) => i.action === 'ERROR') && r.items.some((i) => i.action === 'CREATE' || i.action === 'UPDATE');
}

export const configTransferApi = {
  export: (sections: ConfigSection[], sourceEnv?: string) =>
    http.post<ConfigBundle>('/core/config-transfer/export', undefined, {
      params: { sections: sections.join(','), sourceEnv },
    }),
  import: (bundle: ConfigBundle, dryRun: boolean) =>
    http.post<ImportResult>('/core/config-transfer/import', bundle, { params: { dryRun } }),
  history: () => http.get<TransferHistoryItem[]>('/core/config-transfer/history'),
};

// ------------------------------------------------------------------------------------------------ queries

export const configP2Keys = {
  codeLists: ['core', 'code-list-admin'] as const,
  codeValues: (code: string) => ['core', 'code-list-admin', code, 'values'] as const,
  customFieldTargets: ['core', 'custom-fields', 'targets'] as const,
  customFields: ['core', 'custom-fields'] as const,
  transferHistory: ['core', 'config-transfer', 'history'] as const,
};

export function useCodeLists() {
  return useQuery({ queryKey: configP2Keys.codeLists, queryFn: codeListsApi.lists });
}

export function useCodeValues(code: string | null) {
  return useQuery({
    queryKey: configP2Keys.codeValues(code ?? ''),
    queryFn: () => codeListsApi.values(code as string),
    enabled: code !== null,
  });
}

export function useCodeListMutation<V>(fn: (v: V) => Promise<unknown>) {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: fn,
    onSettled: () => void qc.invalidateQueries({ queryKey: configP2Keys.codeLists }),
  });
}

export function useCustomFieldTargets() {
  return useQuery({ queryKey: configP2Keys.customFieldTargets, queryFn: customFieldsApi.targets });
}

export function useCustomFields() {
  return useQuery({ queryKey: configP2Keys.customFields, queryFn: customFieldsApi.list });
}

export function useSaveCustomField() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ id, body }: { id?: UUID; body: CustomFieldInput }) =>
      id ? customFieldsApi.update(id, body) : customFieldsApi.create(body),
    onSuccess: () => void qc.invalidateQueries({ queryKey: configP2Keys.customFields }),
  });
}

export function useTransferHistory() {
  return useQuery({ queryKey: configP2Keys.transferHistory, queryFn: configTransferApi.history });
}

export function useConfigExport() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ sections, sourceEnv }: { sections: ConfigSection[]; sourceEnv?: string }) =>
      configTransferApi.export(sections, sourceEnv),
    onSettled: () => void qc.invalidateQueries({ queryKey: configP2Keys.transferHistory }),
  });
}

export function useConfigImport() {
  const qc = useQueryClient();
  return useMutation({
    mutationFn: ({ bundle, dryRun }: { bundle: ConfigBundle; dryRun: boolean }) => configTransferApi.import(bundle, dryRun),
    onSettled: () => void qc.invalidateQueries({ queryKey: configP2Keys.transferHistory }),
  });
}
