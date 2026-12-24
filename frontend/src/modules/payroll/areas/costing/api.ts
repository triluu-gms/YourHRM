import { http, type ISODate, type UUID } from '@/shared/api';

/**
 * Payroll phase 2 Dev1 configuration and costing: cost allocation (BR-PAY-114), the Vietnamese starter template
 * (BR-PAY-011), FX policies (BR-PAY-013), net scope rules (BR-PAY-021) and the pay cost estimate (BR-PAY-124).
 * Types restate the backend records; `validTo` is exclusive.
 */

// ------------------------------------------------------------------------------------------------ cost allocation

export const ALLOC_BASES = ['PERCENT', 'PROJECT_TIME'] as const;

export interface Split {
  costCentreId?: UUID | null;
  /** ERP project code (PAY-P2-07), not a UUID. */
  projectCode?: string | null;
  pct: number;
}

export interface AllocRule {
  id: UUID;
  legalEntityId: UUID;
  orgUnitId?: UUID | null;
  employmentId?: UUID | null;
  basis: (typeof ALLOC_BASES)[number];
  splits: Split[];
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
  version: number;
}

export interface AllocRuleBody {
  legalEntityId: UUID;
  orgUnitId?: UUID | null;
  employmentId?: UUID | null;
  basis: string;
  splits: Split[];
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
  version?: number | null;
}

export interface ProjectHours {
  id: UUID;
  employmentId: UUID;
  periodMonth: ISODate;
  costCentreId?: UUID | null;
  /** ERP project code (PAY-P2-07), not a UUID. */
  projectCode?: string | null;
  hours: number;
  source: string;
}

export interface HoursRow {
  employmentId: UUID;
  costCentreId?: UUID | null;
  /** ERP project code (PAY-P2-07), not a UUID. */
  projectCode?: string | null;
  hours: number;
}

export interface AllocShare {
  costCentreId?: UUID | null;
  /** ERP project code (PAY-P2-07), not a UUID. */
  projectCode?: string | null;
  basis: string;
  pct: number;
  amount: number;
}

export interface RunAllocation {
  runId: UUID;
  periodMonth: ISODate;
  employees: number;
  totalCost: number;
  allocated: number;
  items: { employmentId: UUID; cost: number; shares: AllocShare[]; note?: string | null }[];
}

// ------------------------------------------------------------------------------------------------ starter template

export interface Section {
  created: string[];
  existing: string[];
}

export interface ApplyResult {
  id: UUID;
  templateCode: string;
  templateVersion: string;
  validFrom: ISODate;
  legalEntityId?: UUID | null;
  chartOfAccounts?: string | null;
  components: Section;
  structures: Section;
  glMappings: Section;
  warnings: string[];
}

export interface TemplateView {
  code: string;
  version: string;
  components: { code: string; nameVi: string; nameEn: string; type: string; calcMethod: string; siBasis: boolean }[];
  structures: { code: string; nameVi: string; employeeCategoryCode: string; components: string[] }[];
  glMappings: Record<string, { componentCode: string; costCategory: string; debitAccount: string; creditAccount: string }[]>;
}

export interface TemplateApplication {
  id: UUID;
  templateCode: string;
  templateVersion: string;
  legalEntityId?: UUID | null;
  chartOfAccounts?: string | null;
  validFrom: ISODate;
  appliedAt: string;
  result: { components?: Section; structures?: Section; glMappings?: Section; warnings?: string[] };
}

// ------------------------------------------------------------------------------------------------ fx, net scope, estimate

export const RATE_TYPES = ['SBV_CENTRAL', 'BANK_BUY', 'BANK_SELL', 'BANK_TRANSFER'] as const;
export const RATE_DATE_RULES = ['PAY_DATE', 'PERIOD_END', 'PERIOD_START'] as const;

export interface FxPolicy {
  id: UUID;
  legalEntityId?: UUID | null;
  rateType: string;
  rateDateRule: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version: number;
}

export interface NetScopeRule {
  id: UUID;
  payGroupId?: UUID | null;
  componentCodes: string[];
  note?: string | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version: number;
}

export interface EstimateBody {
  basis: 'GROSS' | 'NET';
  amount: number;
  legalEntityId?: UUID | null;
  region?: string | null;
  taxResidency?: string | null;
  dependants?: number | null;
  insured?: boolean | null;
  asOf?: ISODate | null;
}

export interface Estimate {
  basis: string;
  gross: number;
  net: number;
  employeeInsurance: number;
  pit: number;
  employerInsurance: number;
  tradeUnionFee: number;
  employerCost: number;
  employerPit?: number | null;
  region?: string | null;
  asOf: ISODate;
  lines: { code: string; name: string; kind: string; amount: number }[];
  warnings: string[];
}

const P = '/payroll';

export const costingApi = {
  rules: () => http.get<AllocRule[]>(`${P}/cost-allocation-rules`),
  createRule: (b: AllocRuleBody) => http.post<AllocRule>(`${P}/cost-allocation-rules`, b),
  deleteRule: (id: UUID, version: number) => http.delete<void>(`${P}/cost-allocation-rules/${id}`, { params: { version } }),
  hours: (periodMonth: ISODate) => http.get<ProjectHours[]>(`${P}/cost-allocation-hours`, { params: { periodMonth } }),
  saveHours: (periodMonth: ISODate, rows: HoursRow[]) => http.put<ProjectHours[]>(`${P}/cost-allocation-hours`, { periodMonth, rows }),
  deleteHours: (id: UUID) => http.delete<void>(`${P}/cost-allocation-hours/${id}`),
  allocation: (runId: UUID) => http.get<RunAllocation>(`${P}/runs/${runId}/cost-allocation`),
  allocate: (runId: UUID) => http.post<RunAllocation>(`${P}/runs/${runId}/cost-allocation`),

  template: () => http.get<TemplateView>(`${P}/starter-template`),
  applications: () => http.get<TemplateApplication[]>(`${P}/starter-template/applications`),
  applyTemplate: (b: { validFrom?: ISODate | null; legalEntityId?: UUID | null; chartOfAccounts?: string | null }) =>
    http.post<ApplyResult>(`${P}/starter-template/apply`, b),

  fxPolicies: () => http.get<FxPolicy[]>(`${P}/fx-policies`),
  createFxPolicy: (b: Omit<FxPolicy, 'id' | 'version'>) => http.post<FxPolicy>(`${P}/fx-policies`, b),
  deleteFxPolicy: (id: UUID, version: number) => http.delete<void>(`${P}/fx-policies/${id}`, { params: { version } }),

  netScopeRules: () => http.get<NetScopeRule[]>(`${P}/net-scope-rules`),
  createNetScopeRule: (b: Omit<NetScopeRule, 'id' | 'version'>) => http.post<NetScopeRule>(`${P}/net-scope-rules`, b),
  deleteNetScopeRule: (id: UUID, version: number) => http.delete<void>(`${P}/net-scope-rules/${id}`, { params: { version } }),

  estimate: (b: EstimateBody) => http.post<Estimate>(`${P}/cost-estimates`, b),
};
