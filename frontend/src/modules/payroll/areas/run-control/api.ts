import { http, type ISODate, type UUID } from '@/shared/api';
import type { PopulationBody, Run } from '../runs/api';

// Payroll P2 Dev2: run scope / simulation (BR-PAY-073), reversal (BR-PAY-079), close blockers (BR-PAY-080),
// 13th-month / Tết bonus rules (BR-PAY-070/077 P2).

export const SCOPE_KINDS = ['FULL', 'SUBSET', 'SINGLE'] as const;
export const RUN_MODES = ['LIVE', 'SIMULATION'] as const;
/** Run types that may be narrowed or simulated (`RunScopes.subsetAllowed`). */
export const SCOPED_RUN_TYPES = ['REGULAR', 'OFFCYCLE', 'BONUS', 'CORRECTION'] as const;

/** `RunScopeService.ScopeView`. */
export interface RunScope {
  runId: UUID;
  scopeKind: (typeof SCOPE_KINDS)[number];
  mode: (typeof RUN_MODES)[number];
  population: Record<string, unknown>;
  note?: string | null;
}

export interface ScopedRunBody {
  payGroupId: UUID;
  payPeriodId: UUID;
  runType: string;
  mode: string;
  scopeKind?: string | null;
  population?: PopulationBody | null;
  note?: string | null;
}

export interface ScopedRun {
  run: Run;
  scope: RunScope;
}

/** `ReversalService.ReversalView`. */
export interface Reversal {
  id: UUID;
  originalRunId: UUID;
  originalRunNo?: string | null;
  reversalRunId?: UUID | null;
  reason: string;
  requestedBy: UUID;
  requestedAt: string;
  workflowInstanceId?: UUID | null;
  status: 'PENDING' | 'APPLIED' | 'REJECTED' | 'WITHDRAWN' | 'FAILED';
  decidedBy?: UUID | null;
  decidedAt?: string | null;
  failure?: string | null;
}

export const CLOSE_LEVELS = ['OFF', 'WARN', 'BLOCK'] as const;

export interface CloseCatalogueEntry {
  code: string;
  suggestedLevel: string;
}

/** `CloseBlocks.Rule`; `legalEntityId` null = tenant-wide. */
export interface CloseRule {
  id: UUID;
  legalEntityId?: UUID | null;
  code: string;
  level: (typeof CLOSE_LEVELS)[number];
  maxCount: number;
  note?: string | null;
  version: number;
}

export interface CloseFinding {
  code: string;
  level: string;
  count: number;
  maxCount: number;
  fired: boolean;
}

export interface CloseOutcome {
  outcome: 'PASSED' | 'WARNED' | 'BLOCKED';
  findings: CloseFinding[];
}

export const BONUS_KINDS = ['THIRTEENTH_MONTH', 'TET_BONUS'] as const;
export const BONUS_BASES = ['FIXED_AMOUNT', 'BASE_SALARY', 'AVERAGE_BASE_SALARY'] as const;
export const LEAVER_POLICIES = ['EXCLUDED', 'PRORATED'] as const;
export const PRORATIONS = ['NONE', 'MONTHS_WORKED', 'DAYS_WORKED'] as const;

/** `BonusStore.RuleRow`. */
export interface BonusRule {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn?: string | null;
  kind: string;
  legalEntityId?: UUID | null;
  componentCode: string;
  basisKind: string;
  fixedAmount?: number | null;
  multiplier: number;
  minServiceMonths: number;
  excludedWorkerCategories: string[];
  excludedContractTypes: string[];
  leaverPolicy: string;
  prorationMethod: string;
  monthMinDays: number;
  roundingUnit: number;
  settlementProrata: boolean;
  status: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
  version: number;
}

export interface BonusRuleBody {
  code?: string;
  nameVi: string;
  nameEn?: string | null;
  bonusKind: string;
  legalEntityId?: UUID | null;
  componentCode: string;
  basisKind: string;
  fixedAmount?: number | null;
  multiplier?: number | null;
  minServiceMonths?: number | null;
  excludedWorkerCategories?: string[];
  excludedContractTypes?: string[];
  leaverPolicy: string;
  prorationMethod: string;
  monthMinDays?: number | null;
  roundingUnit?: number | null;
  settlementProrata?: boolean;
  status?: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  note?: string | null;
  version?: number;
}

export interface EligibilityRow {
  id: UUID;
  employmentId: UUID;
  legalEntityId: UUID;
  employeeNo?: string | null;
  eligible: boolean;
  reasonCode: string;
  serviceMonths: number;
  workedUnits: number;
  prorationFactor: number;
  basisAmount: number;
  amount: number;
  status: 'COMPUTED' | 'APPLIED' | 'SUPERSEDED';
  payPeriodId?: UUID | null;
}

export interface EligibilitySummary {
  ruleId: UUID;
  year: number;
  legalEntityId?: UUID | null;
  employees: number;
  eligible: number;
  totalAmount: number;
  rows: EligibilityRow[];
}

export interface ApplyResult {
  inputBatchId: UUID;
  applied: number;
  totalAmount: number;
}

export const runControlApi = {
  createScoped: (b: ScopedRunBody) => http.post<ScopedRun>('/payroll/run-scopes', b),
  scope: (runId: UUID) => http.get<RunScope>(`/payroll/run-scopes/${runId}`),
  reversals: (runId: UUID) => http.get<Reversal[]>(`/payroll/runs/${runId}/reversals`),
  requestReversal: (runId: UUID, reason: string) => http.post<Reversal>(`/payroll/runs/${runId}/reversals`, { reason }),
  withdrawReversal: (runId: UUID, id: UUID) => http.post<Reversal>(`/payroll/runs/${runId}/reversals/${id}/withdraw`),
  closeCatalogue: () => http.get<CloseCatalogueEntry[]>('/payroll/close-rules/catalogue'),
  closeRules: () => http.get<CloseRule[]>('/payroll/close-rules'),
  saveCloseRule: (b: { legalEntityId?: UUID | null; ruleCode: string; level: string; maxCount?: number; version?: number }) =>
    http.put<CloseRule>('/payroll/close-rules', b),
  deleteCloseRule: (id: UUID) => http.delete(`/payroll/close-rules/${id}`),
  closePreview: (runId: UUID) => http.get<CloseOutcome>(`/payroll/close-rules/runs/${runId}/preview`),
  bonusRules: () => http.get<BonusRule[]>('/payroll/bonus-rules'),
  createBonusRule: (b: BonusRuleBody) => http.post<BonusRule>('/payroll/bonus-rules', b),
  updateBonusRule: (id: UUID, b: BonusRuleBody) => http.put<BonusRule>(`/payroll/bonus-rules/${id}`, b),
  computeEligibility: (id: UUID, b: { year: number; referenceDate?: ISODate | null; legalEntityId?: UUID | null }) =>
    http.post<EligibilitySummary>(`/payroll/bonus-rules/${id}/eligibility`, b),
  eligibility: (id: UUID, year: number, legalEntityId?: UUID | null) =>
    http.get<EligibilitySummary>(`/payroll/bonus-rules/${id}/eligibility`, { params: { year, legalEntityId: legalEntityId ?? undefined } }),
  applyEligibility: (id: UUID, b: { year: number; legalEntityId?: UUID | null; payPeriodId: UUID }) =>
    http.post<ApplyResult>(`/payroll/bonus-rules/${id}/apply`, b),
};
