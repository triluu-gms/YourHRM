import { http, type ISODate, type UUID } from '@/shared/api';

export const RUN_TYPES = ['REGULAR', 'OFFCYCLE', 'BONUS', 'FINAL_SETTLEMENT', 'CORRECTION', 'COMPARISON'] as const;
export const RUN_STATUSES = ['DRAFT', 'CALCULATED', 'SUBMITTED', 'APPROVED', 'REJECTED', 'PAID', 'CLOSED', 'CANCELLED', 'UNLOCKED', 'REVERSED'] as const;
/** `RunTypes.SUBTYPES`. */
export const RUN_SUBTYPES: Record<string, string[]> = {
  OFFCYCLE: ['ADVANCE', 'PIT_FINALISATION_ADJ'],
  BONUS: ['THIRTEENTH_MONTH', 'TET_BONUS'],
  CORRECTION: ['PIT_FINALISATION_ADJ'],
};
export const PIT_MONTH_MODES = ['PAYMENT_MONTH', 'ACCRUAL_MONTH'] as const;
/** Run types whose employees and components are chosen (US-PAY-084). */
export const POPULATION_TYPES = ['OFFCYCLE', 'BONUS', 'CORRECTION'];
/** Statuses in which a run can be (re)calculated. */
export const CALCULABLE = ['DRAFT', 'CALCULATED', 'REJECTED', 'UNLOCKED'];
export const EMPLOYEE_STATUSES = ['OK', 'WARNING', 'EXCEPTION', 'EXCLUDED', 'ERROR'] as const;

export type RunStatus = (typeof RUN_STATUSES)[number];

export interface Totals {
  headcount?: number | null;
  gross?: number | null;
  net?: number | null;
  pit?: number | null;
  siEmployee?: number | null;
  siEmployer?: number | null;
  employerCost?: number | null;
}

export interface AttendanceView {
  attPeriodId: UUID;
  attResultId: UUID;
  resultVersion: number;
  scope: string;
  kind: string;
  employmentId?: UUID | null;
  holdStatus: string;
  attHoldId?: UUID | null;
  holdAcquiredAt?: string | null;
  holdReleasedAt?: string | null;
  releaseReason?: string | null;
  lockedConfirmedAt?: string | null;
  supersededAt?: string | null;
}

/** `RunService.RunView`. */
export interface Run {
  id: UUID;
  runNo: string;
  payGroupId: UUID;
  payPeriodId: UUID;
  legalEntityId: UUID;
  periodMonth: ISODate;
  runType: string;
  subtypeCode?: string | null;
  status: RunStatus;
  calcMode?: 'PROVISIONAL' | 'FINAL' | null;
  calcPhase: 'NONE' | 'SNAPSHOTTING' | 'CALCULATING' | 'DONE' | 'FAILED';
  calcSeq: number;
  calcStartedAt?: string | null;
  calcFinishedAt?: string | null;
  calcError?: string | null;
  chunkCount?: number | null;
  chunksDone: number;
  pitMonthMode?: string | null;
  taxMonth?: ISODate | null;
  paymentDate?: ISODate | null;
  configSnapshotId?: UUID | null;
  legalPackId?: UUID | null;
  legalPackVersion?: number | null;
  codeVersion?: string | null;
  peopleWatermark?: string | null;
  inputCutoffAt?: string | null;
  stale: boolean;
  staleReason?: string | null;
  inputsChanged: boolean;
  workflowInstanceId?: UUID | null;
  approvalVersion: number;
  submittedAt?: string | null;
  submittedBy?: UUID | null;
  approvedAt?: string | null;
  approvedBy?: UUID | null;
  rejectedAt?: string | null;
  cancelledAt?: string | null;
  cancelReason?: string | null;
  paidAt?: string | null;
  closedAt?: string | null;
  unlockSeq: number;
  unlockedAt?: string | null;
  finalSettlementId?: UUID | null;
  totals?: Totals | null;
  attendance: AttendanceView[];
  version: number;
  population?: Record<string, unknown> | null;
  enabledComponents?: string[] | null;
}

export interface PopulationBody {
  employmentIds?: UUID[] | null;
  employeeNos?: string[] | null;
  orgUnitIds?: UUID[] | null;
  workerCategoryCodes?: string[] | null;
  employeeCategoryCodes?: string[] | null;
  components?: string[] | null;
}

export interface CreateRunBody {
  payGroupId: UUID;
  payPeriodId: UUID;
  runType: string;
  subtypeCode?: string | null;
  pitMonthMode?: string | null;
  finalSettlementId?: UUID | null;
  population?: Omit<PopulationBody, 'components'> | null;
  components?: string[] | null;
}

export interface RunEmployee {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  personId?: UUID | null;
  orgUnitId?: UUID | null;
  chunkNo: number;
  calcSeq: number;
  status: (typeof EMPLOYEE_STATUSES)[number];
  payBasis?: 'GROSS' | 'NET' | null;
  gross?: number | null;
  taxable?: number | null;
  siEmployee?: number | null;
  siEmployer?: number | null;
  pit?: number | null;
  deductions?: number | null;
  net?: number | null;
  employerCost?: number | null;
  exceptions?: Record<string, unknown>[] | null;
  resultSha256?: string | null;
}

export interface ResultLine {
  componentCode: string;
  componentName?: string | null;
  componentType?: string | null;
  lineSeq: number;
  segmentKey?: string | null;
  segmentFrom?: ISODate | null;
  segmentTo?: ISODate | null;
  quantity?: number | null;
  rate?: number | null;
  amount?: number | null;
  amountUnrounded?: number | null;
  taxable?: number | null;
  exempt?: number | null;
  kind?: string | null;
  detail?: string | null;
  retroOfPeriod?: ISODate | null;
}

export interface EmployeeDetail {
  employee: RunEmployee;
  lines: ResultLine[];
  contributions: Record<string, unknown>[];
  sources?: Record<string, unknown> | null;
}

export interface Finding {
  code: string;
  severity: string;
  message: string;
}

export interface ExceptionRow extends Finding {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
}

export interface ExceptionReport {
  runId: UUID;
  status: string;
  blocking: boolean;
  run: Finding[];
  employees: ExceptionRow[];
  byCode: Record<string, number>;
}

export interface ChangeView {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  calcSeq: number;
  previousCalcSeq?: number | null;
  kind: string;
  componentCode?: string | null;
  previous?: number | null;
  current?: number | null;
  delta?: number | null;
}

export interface Reproduction {
  runId: UUID;
  checked: number;
  matched: number;
  mismatches: { employmentId: UUID; employeeNo: string; storedSha256?: string | null; replayedSha256?: string | null; matched: boolean; error?: string | null }[];
}

export interface UnlockRequest {
  id: UUID;
  runId: UUID;
  reason: string;
  requestedBy?: UUID | null;
  requestedAt: string;
  workflowInstanceId?: UUID | null;
  status: string;
  decidedBy?: UUID | null;
  decidedAt?: string | null;
  unlockSeq?: number | null;
  failure?: string | null;
}

export interface AuditObjects {
  runId: UUID;
  runNo: string;
  objects: { module: string; objectType: string; objectId: string; label?: string | null; status?: string | null; createdAt?: string | null }[];
}

const R = '/payroll/runs';

export const runsApi = {
  list: (params: { payGroupId?: UUID; payPeriodId?: UUID; status?: string; runType?: string }) => http.get<Run[]>(R, { params: { ...params } }),
  get: (id: UUID) => http.get<Run>(`${R}/${id}`),
  create: (body: CreateRunBody) => http.post<Run>(R, body),
  remove: (id: UUID) => http.delete(`${R}/${id}`),
  calculate: (id: UUID) => http.post<Run>(`${R}/${id}/calculate`),
  cancel: (id: UUID, reason: string) => http.post<Run>(`${R}/${id}/cancel`, { reason }),
  population: (id: UUID, body: PopulationBody) => http.put<{ run: Run; unknownEmployeeNos: string[] }>(`${R}/${id}/population`, body),
  deferInputChanges: (id: UUID) => http.post<Run>(`${R}/${id}/defer-input-changes`),
  employees: (id: UUID, status?: string) => http.get<RunEmployee[]>(`${R}/${id}/employees`, { params: { status } }),
  employee: (id: UUID, employmentId: UUID) => http.get<EmployeeDetail>(`${R}/${id}/employees/${employmentId}`),
  exceptions: (id: UUID) => http.get<ExceptionReport>(`${R}/${id}/exceptions`),
  changes: (id: UUID) => http.get<ChangeView[]>(`${R}/${id}/changes`),
  reproduce: (id: UUID) => http.post<Reproduction>(`${R}/${id}/reproduce`),
  submit: (id: UUID) => http.post<Run>(`${R}/${id}/submit`),
  withdraw: (id: UUID) => http.post<Run>(`${R}/${id}/withdraw`),
  releaseHold: (id: UUID, reason?: string) => http.post<Run>(`${R}/${id}/release-hold`, { reason: reason ?? null }),
  requestUnlock: (id: UUID, reason: string) => http.post<UnlockRequest>(`${R}/${id}/unlock-requests`, { reason }),
  unlockRequests: (id: UUID) => http.get<UnlockRequest[]>(`${R}/${id}/unlock-requests`),
  paid: (id: UUID, paidOn: ISODate) => http.post<Run>(`${R}/${id}/paid`, { paidOn }),
  close: (id: UUID) => http.post<Run>(`${R}/${id}/close`),
  audit: (id: UUID) => http.get<AuditObjects>(`${R}/${id}/audit-objects`),
};

// ------------------------------------------------------------------------------------------------ simulation

export interface SimulationRequest {
  employmentId: UUID;
  payPeriodId: UUID;
  salary?: {
    payBasis?: 'GROSS' | 'NET' | null;
    salaryKind?: string | null;
    baseSalaryAmount?: number | null;
    agreedNetAmount?: number | null;
    siSalaryAmount?: number | null;
    probationPct?: number | null;
    allowances?: { componentCode: string; amount: number; inSiSalary?: boolean | null }[];
  } | null;
  attendance?: { category: string; quantity: number; precededByDayOt?: boolean | null }[];
  inputs?: { componentCode: string; amount: number; effectiveDate?: ISODate | null }[];
  ignoreTimesheet?: boolean;
  /** True: a payment on top of the tax month's approved runs (combined, BR-PAY-052); false: stands in for the REGULAR run. */
  asAdditionalPayment?: boolean;
}

/** What earlier payments of the tax month brought into the simulated PIT (FE-BUG-024); `runs` = 0 when none. */
export interface SimPrior {
  taxMonth?: ISODate | null;
  asAdditionalPayment: boolean;
  taxableIncome?: number | null;
  employeeInsurance?: number | null;
  otherDeductions?: number | null;
  pitWithheld?: number | null;
  runs: number;
}

export interface SimLine {
  code: string;
  name?: string | null;
  kind?: string | null;
  detail?: string | null;
  segmentFrom?: ISODate | null;
  segmentTo?: ISODate | null;
  quantity?: number | null;
  rate?: number | null;
  amountUnrounded?: number | null;
  amount?: number | null;
  taxable?: number | null;
  exempt?: number | null;
}

export interface Contribution {
  type: string;
  status: string;
  reason?: string | null;
  basis?: number | null;
  cap?: number | null;
  eeRatePct?: number | null;
  erRatePct?: number | null;
  employee?: number | null;
  employer?: number | null;
}

export interface SimulationView {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  period: { id: UUID; payGroupId: UUID; periodMonth: ISODate; periodStart: ISODate; periodEnd: ISODate; stdDayMethod: string };
  stdDays?: number | null;
  stdHours?: number | null;
  sources?: { salaryRecordIds?: UUID[]; attendanceResultId?: UUID | null; attendanceResultVersion?: number | null; notes?: string[] } | null;
  prior?: SimPrior | null;
  result: {
    segments: { from: ISODate; to: ISODate; payBasis: string; base?: number | null; paidDays?: number | null; workedDays?: number | null; leaveDays?: number | null; unpaidDays?: number | null; stdDays?: number | null; reasons?: string[] }[];
    lines: SimLine[];
    totals: {
      gross?: number | null;
      employeeInsurance?: number | null;
      employerInsurance?: number | null;
      taxableIncome?: number | null;
      familyDeduction?: number | null;
      assessable?: number | null;
      pit?: number | null;
      deductions?: number | null;
      net?: number | null;
    };
    grossedUp?: { target?: number | null; base?: number | null; iterations?: number | null; employerPit?: number | null } | null;
    contributions: Contribution[];
    exceptions: Finding[];
    pit?: { taxMonth?: ISODate | null; residency?: string | null; method?: string | null; taxable?: number | null; exempt?: number | null; insurance?: number | null; selfDeduction?: number | null; dependants?: number | null; dependantDeduction?: number | null; assessable?: number | null; amount?: number | null } | null;
  };
}

/** The payroll register and variance report of a run as Excel (US-PAY-035, BR-PAY-075). */
export const registerApi = {
  registerPath: (id: UUID) => `${R}/${id}/register/xlsx`,
  variancePath: (id: UUID) => `${R}/${id}/variance/xlsx`,
};

export const simulationApi = {
  run: (body: SimulationRequest) => http.post<SimulationView>('/payroll/simulations', body),
};
