import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import type { RunUsage } from '../../common';

const BASE = '/payroll/components';

// ------------------------------------------------------------------------------------------------ codes

/** `pay.salary_component.component_type` (BR-PAY-001). */
export const COMPONENT_TYPES = ['EARNING', 'ALLOWANCE', 'DEDUCTION', 'EMPLOYER_CONTRIBUTION', 'INFORMATION'] as const;
export type ComponentType = (typeof COMPONENT_TYPES)[number];

export const CALC_METHODS = ['FIXED', 'FORMULA', 'MANUAL', 'IMPORT', 'ATTENDANCE'] as const;
export type CalcMethod = (typeof CALC_METHODS)[number];

export const PIT_TREATMENTS = ['TAXABLE', 'EXEMPT', 'PARTIAL_EXEMPT'] as const;
export type PitTreatment = (typeof PIT_TREATMENTS)[number];

export const CAP_PERIODS = ['MONTH', 'YEAR'] as const;
export const PRORATION_BASES = ['STD_DAYS', 'STD_HOURS', 'CALENDAR_DAYS'] as const;
export const NON_PRORATED_RULES = ['FULL', 'NONE', 'THRESHOLD'] as const;
export const GROSS_NET_SCOPES = ['GROSS', 'NET', 'BOTH'] as const;
export const ROUNDING_MODES = ['HALF_UP', 'DOWN', 'UP', 'HALF_EVEN'] as const;
export const ROUNDING_UNITS = [0.0001, 0.01, 1, 10, 100, 1000] as const;

/** `salary_component_code_ck`. */
export const COMPONENT_CODE_PATTERN = /^[A-Z][A-Z0-9_]{1,39}$/;

/** Boolean flags of a version, in display order (BR-PAY-002: each independent of the others). */
export const BOOLEAN_FLAGS = [
  'siBasis',
  'tuBasis',
  'thirteenthMonthBasis',
  'leavePayBasis',
  'severanceBasis',
  'otRateBasis',
  'netGuaranteed',
] as const;
export type BooleanFlag = (typeof BOOLEAN_FLAGS)[number];

/**
 * System components whose PIT / SI flags are fixed (decision PAY-P2-27; server `LockedFlags`): ADVANCE_PAY is
 * PIT-exempt and in neither the SI nor the trade-union basis, so a salary advance is not taxed or insured twice.
 */
export const LOCKED_FLAG_CODES: readonly string[] = ['ADVANCE_PAY'];
export const LOCKED_FLAGS: readonly BooleanFlag[] = ['siBasis', 'tuBasis'];

// ------------------------------------------------------------------------------------------------ records

/** `ComponentCatalogueService.ComponentView`. */
export interface PayComponent {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  type: ComponentType;
  contractAllowance: boolean;
  /** Engine-owned (SI_EE, PIT, NET…): code and type cannot change. */
  system: boolean;
  status: 'ACTIVE' | 'INACTIVE';
  version: number;
}

export interface ComponentFlags {
  pitTreatment: PitTreatment;
  pitCapParamKey?: string | null;
  pitCapAmount?: number | null;
  pitCapPeriod?: 'MONTH' | 'YEAR' | null;
  siBasis: boolean;
  tuBasis: boolean;
  prorated: boolean;
  prorationBasis?: string | null;
  nonProratedRule?: string | null;
  nonProratedThresholdDays?: number | null;
  grossNetScope: 'GROSS' | 'NET' | 'BOTH';
  netGuaranteed: boolean;
  thirteenthMonthBasis: boolean;
  leavePayBasis: boolean;
  severanceBasis: boolean;
  otRateBasis: boolean;
}

/** `ComponentCatalogueService.VersionView`; `validTo` is exclusive. */
export interface ComponentVersion {
  id: UUID;
  componentId: UUID;
  validFrom: ISODate;
  validTo?: ISODate | null;
  calcMethod: CalcMethod;
  formulaId?: UUID | null;
  defaultAmount?: number | null;
  currencyCode: string;
  roundingMode: string;
  roundingUnit: number;
  payslipGroup?: string | null;
  displayOrder: number;
  showOnPayslip: boolean;
  flags: ComponentFlags;
  status: 'DRAFT' | 'ACTIVE' | 'RETIRED';
  version: number;
}

/** `ComponentCatalogueService.HistoryEntry`. */
export interface HistoryEntry {
  version: ComponentVersion;
  predecessorId?: UUID | null;
  successorId?: UUID | null;
  endsOnActivation?: UUID | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
  updatedAt: ISOInstant;
  updatedBy?: UUID | null;
  inUse: boolean;
  usedBy: RunUsage[];
}

export interface CatalogueEntry {
  component: PayComponent;
  version?: ComponentVersion | null;
}

export interface ActivationResult {
  activated: ComponentVersion;
  ended?: ComponentVersion | null;
}

/** `FormulaAuthoringService.Dependencies`. */
export interface Dependencies {
  component: string;
  asOf: ISODate;
  calcMethod?: string | null;
  formula?: { formulaId: UUID; formulaCode: string; versionId: UUID; versionNo: number; dependencies: string[] } | null;
  dependsOn: string[];
  dependsOnTransitive: string[];
  usedBy: string[];
  usedByTransitive: string[];
}

/** `PitSplitPreviewService.Preview`. */
export interface PitSplitPreview {
  componentId: UUID;
  componentCode: string;
  versionId: UUID;
  versionStatus: string;
  periodDate: ISODate;
  pitTreatment: PitTreatment;
  capKind?: string | null;
  cap?: number | null;
  capPeriod?: string | null;
  maxTaxablePct?: number | null;
  capSource?: string | null;
  capKey?: string | null;
  legalValue?: number | null;
  companyAmount?: number | null;
  legalPackVersion?: number | null;
  legalOverridden?: boolean | null;
  amount: number;
  exempt: number;
  taxable: number;
  capRemainingBefore?: number | null;
  usedInPeriodAfter?: number | null;
  taxableLimit?: number | null;
}

export interface PresetResult {
  validFrom: ISODate;
  created: string[];
  completed: string[];
  existing: string[];
  incomplete: { code: string; reason: string }[];
  warnings: string[];
}

// ------------------------------------------------------------------------------------------------ requests

export interface ComponentBody {
  code?: string | null;
  nameVi: string;
  nameEn?: string | null;
  type: ComponentType;
  contractAllowance: boolean;
  status?: string | null;
  version?: number | null;
}

export interface VersionBody {
  validFrom: ISODate;
  validTo?: ISODate | null;
  calcMethod: CalcMethod;
  formulaId?: UUID | null;
  defaultAmount?: number | null;
  currencyCode?: string | null;
  roundingMode?: string | null;
  roundingUnit?: number | null;
  payslipGroup?: string | null;
  displayOrder?: number | null;
  showOnPayslip?: boolean | null;
  flags: Partial<ComponentFlags>;
  version?: number | null;
}

export interface PitSplitParams {
  date?: ISODate;
  amount?: number;
  usedInPeriod?: number;
  otherTaxableIncome?: number;
  versionId?: UUID;
  legalEntityId?: UUID;
}

export const componentsApi = {
  list: (params: { type?: string; status?: string }) => http.get<PayComponent[]>(BASE, { params }),
  asOf: (date: ISODate) => http.get<CatalogueEntry[]>(`${BASE}/as-of`, { params: { date } }),
  get: (id: UUID) => http.get<PayComponent>(`${BASE}/${id}`),
  create: (body: ComponentBody) => http.post<PayComponent>(BASE, body),
  update: (id: UUID, body: ComponentBody) => http.put<PayComponent>(`${BASE}/${id}`, body),
  deactivate: (id: UUID, version: number) => http.post<PayComponent>(`${BASE}/${id}/deactivate`, { version }),
  reactivate: (id: UUID, version: number) => http.post<PayComponent>(`${BASE}/${id}/reactivate`, { version }),

  history: (id: UUID) => http.get<HistoryEntry[]>(`${BASE}/${id}/versions/history`),
  createVersion: (id: UUID, body: VersionBody) => http.post<ComponentVersion>(`${BASE}/${id}/versions`, body),
  updateVersion: (id: UUID, versionId: UUID, body: VersionBody) =>
    http.put<ComponentVersion>(`${BASE}/${id}/versions/${versionId}`, body),
  deleteVersion: (id: UUID, versionId: UUID, version: number) =>
    http.delete<void>(`${BASE}/${id}/versions/${versionId}`, { params: { version } }),
  activate: (id: UUID, versionId: UUID, version: number, closeOpenEnded: boolean) =>
    http.post<ActivationResult>(`${BASE}/${id}/versions/${versionId}/activate`, { version, closeOpenEnded }),
  supersede: (id: UUID, versionId: UUID, validFrom: ISODate) =>
    http.post<ComponentVersion>(`${BASE}/${id}/versions/${versionId}/supersede`, { validFrom }),
  retire: (id: UUID, versionId: UUID, version: number) =>
    http.post<ComponentVersion>(`${BASE}/${id}/versions/${versionId}/retire`, { version }),

  dependencies: (id: UUID, asOf: ISODate) => http.get<Dependencies>(`${BASE}/${id}/dependencies`, { params: { asOf } }),
  pitSplit: (id: UUID, params: PitSplitParams) => http.get<PitSplitPreview>(`${BASE}/${id}/pit-split`, { params: { ...params } }),
  createPresets: (body: { validFrom?: ISODate | null; companyCaps?: Record<string, number> }) =>
    http.post<PresetResult>(`${BASE}/pit-exempt-presets`, body),
};
