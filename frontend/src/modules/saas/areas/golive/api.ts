import { http, saveBlob, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/*
 * The go-live onboarding programme (EP-SAAS-09, US-SAAS-059..070). Types restate the records of `GoLiveController`
 * (`GoLiveService`, `AdjustmentService`, `ComparisonService`, `GoLiveStore` and the shared `OpeningBalanceImports.JobInfo`).
 * The uploads themselves go through Core's import centre (`/core/imports`); the column mapping of an opening-balance
 * job is Core's `POST /core/imports/jobs/{id}/column-mappings` (US-SAAS-062).
 */

// ------------------------------------------------------------------------------------------------ plan / catalogue

/** `OpeningBalanceImports.JobInfo`: the latest import job of a type for the legal entity. */
export interface JobInfo {
  jobId: UUID;
  importType: string;
  mode?: string | null;
  status: string;
  legalEntityId?: UUID | null;
  asOfDate?: ISODate | null;
  rowCount: number;
  errorCount: number;
  warningCount: number;
  unmappedColumns: number;
  mismatches: number;
  waivers: number;
  createdAt: ISOInstant;
  signedOffAt?: ISOInstant | null;
  committedAt?: ISOInstant | null;
}

/** `GoLiveService.TemplateView`; `stepNo` 0 is the optional legacy-payroll comparison template. */
export interface TemplateView {
  step: string;
  stepNo: number;
  stepNameVi: string;
  stepNameEn: string;
  importType: string;
  anchor: boolean;
  registered: boolean;
  ownerModule?: string | null;
  nameVi?: string | null;
  nameEn?: string | null;
  templateVersion?: string | null;
  dependsOn: string[];
  controlChecks: string[];
  templateUrlVi?: string | null;
  templateUrlEn?: string | null;
  latestJob?: JobInfo | null;
}

export const PLAN_STATUSES = ['OPEN', 'LOCKED'] as const;

/** `GoLiveService.PlanView`. */
export interface PlanView {
  id: UUID;
  legalEntityId: UUID;
  legalEntityCode: string;
  goLiveMonth: ISODate;
  cutoffDate: ISODate;
  taxYearStart: ISODate;
  taxYear: number;
  status: 'OPEN' | 'LOCKED' | string;
  skippedSteps: string[];
  comparisonTolerance: number | string;
  note?: string | null;
  lockedAt?: ISOInstant | null;
  lockedByRunId?: UUID | null;
  lockedByRunNo?: string | null;
  lockedPeriodMonth?: ISODate | null;
  signedOff: boolean;
}

export interface PlanRequest {
  legalEntityId?: UUID | null;
  goLiveMonth?: ISODate | null;
  skippedSteps?: string[] | null;
  comparisonTolerance?: number | null;
  note?: string | null;
}

/** P9 steps that the customer may declare "no data" (`LoadStep.skippable`). */
export const SKIPPABLE_STEPS = ['SALARY_HISTORY', 'SI_HISTORY', 'LEAVE', 'LOAN'] as const;

export const STEP_STATUSES = ['DONE', 'SKIPPED', 'NOT_REQUIRED', 'IN_PROGRESS', 'NOT_STARTED'] as const;

export interface TypeStatus {
  importType: string;
  registered: boolean;
  latestJob?: JobInfo | null;
}

export interface StepView {
  step: string;
  stepNo: number;
  nameVi: string;
  nameEn: string;
  required: boolean;
  skippable: boolean;
  status: string;
  mayLoad: boolean;
  importTypes: TypeStatus[];
}

/** `code`: STEP_NOT_DONE, UNMAPPED_COLUMNS, JOB_NOT_COMMITTED or MISSING_MONTHS (subject = employee no). */
export interface Blocker {
  code: string;
  subject: string;
  messageVi: string;
  messageEn: string;
  details: string[];
}

export interface ChecklistItem {
  code: string;
  labelVi: string;
  labelEn: string;
  done: boolean;
}

export interface Dashboard {
  plan: PlanView;
  steps: StepView[];
  blockers: Blocker[];
  checklist: ChecklistItem[];
  readyForSignOff: boolean;
}

// ------------------------------------------------------------------------------------------------ control totals

export const CONTROL_SOURCES = ['LEGACY_PAYROLL', 'VSS_C12', 'PIT_05KK', 'LEAVE_REPORT', 'LOAN_REGISTER', 'OTHER'] as const;

/** `GoLiveStore.ControlTotal`. */
export interface ControlTotal {
  id: UUID;
  source: string;
  metric: string;
  grainKey: string;
  value: number | string;
  enteredBy?: UUID | null;
  enteredAt?: ISOInstant | null;
}

/** A null `value` deletes the metric × grain. */
export interface ControlTotalRequest {
  source?: string | null;
  metric: string;
  grainKey?: string | null;
  value: number | string | null;
}

// ------------------------------------------------------------------------------------------------ reconciliation

export const LINE_STATUSES = ['MATCHED', 'EXPLAINED', 'UNEXPLAINED'] as const;

/** `GoLiveService.ReportLine`: `source` CONTROL_SHEET (Core's per-job check) or CUSTOMER_TOTAL. */
export interface ReportLine {
  key: string;
  source: 'CONTROL_SHEET' | 'CUSTOMER_TOTAL' | string;
  importType?: string | null;
  checkCode: string;
  grainKey: string;
  controlValue?: number | string | null;
  importedValue?: number | string | null;
  difference?: number | string | null;
  tolerance?: number | string | null;
  status: string;
  explanation?: string | null;
}

export interface Report {
  plan: PlanView;
  lines: ReportLine[];
  differenceCount: number;
  unexplainedCount: number;
  blockers: Blocker[];
  sha256: string;
}

export interface NoteRequest {
  key: string;
  grainKey: string;
  explanation: string;
}

/** `status` PENDING, SIGNED or SUPERSEDED. `lines` only on the single-run read: `{lines, blockers}`. */
export interface RunView {
  id: UUID;
  runNo: number;
  status: string;
  linesSha256: string;
  lineCount: number;
  differenceCount: number;
  unexplainedCount: number;
  blockerCount: number;
  hrSignedBy?: UUID | null;
  hrSignedAt?: ISOInstant | null;
  financeSignedBy?: UUID | null;
  financeSignedAt?: ISOInstant | null;
  createdAt: ISOInstant;
  createdBy?: UUID | null;
  lines?: { lines?: ReportLine[]; blockers?: Blocker[] } | null;
}

export type SignRole = 'HR' | 'FINANCE';

// ------------------------------------------------------------------------------------------------ adjustments

/** Only the YTD ledger is adjustable through a batch for now (`AdjustmentService.SUPPORTED`). */
export const ADJUSTMENT_LEDGERS = ['YTD'] as const;
export const BATCH_STATUSES = ['DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED', 'APPLIED'] as const;

export interface AdjustmentLine {
  lineNo: number;
  ledger: string;
  employeeNo: string;
  month: ISODate;
  code: string;
  delta: number | string;
  note?: string | null;
}

export interface LineRequest {
  ledger: string;
  employeeNo: string;
  month: ISODate;
  code: string;
  delta: number | string;
  note?: string | null;
}

export interface BatchRequest {
  reason: string;
  lines: LineRequest[];
}

export interface BatchView {
  id: UUID;
  batchNo: string;
  legalEntityId: UUID;
  reason: string;
  status: string;
  requestedBy?: UUID | null;
  submittedAt?: ISOInstant | null;
  decidedBy?: UUID | null;
  decidedAt?: ISOInstant | null;
  decisionNote?: string | null;
  appliedLedgers?: string[] | null;
  appliedAt?: ISOInstant | null;
  createdAt: ISOInstant;
  lines: AdjustmentLine[];
}

export interface DecisionRequest {
  approve: boolean;
  note?: string | null;
}

// ------------------------------------------------------------------------------------------------ comparison

/** `status` MATCHED, DIFFERENT, UNMAPPED (legacy item without a Payroll element). */
export interface ComparisonRow {
  employeeNo: string;
  fullName?: string | null;
  elementCode?: string | null;
  legacyCodes?: string | null;
  legacyAmount?: number | string | null;
  yourhrmAmount?: number | string | null;
  difference?: number | string | null;
  status: string;
  note?: string | null;
}

export interface ComparisonView {
  planId: UUID;
  runId: UUID;
  runNo: string;
  runStatus: string;
  /** yyyy-MM */
  periodMonth: string;
  tolerance: number | string;
  employeeCount: number;
  differenceCount: number;
  unmappedCount: number;
  notedCount: number;
  rows: ComparisonRow[];
}

export interface ComparisonNoteRequest {
  employeeNo: string;
  elementCode: string;
  note: string;
}

// ------------------------------------------------------------------------------------------------ outside SaaS

/** Payroll runs of type COMPARISON (`GET /payroll/runs?runType=COMPARISON`); only the fields the screen uses. */
export interface PayrollRunRef {
  id: UUID;
  runNo: string;
  legalEntityId: UUID;
  periodMonth: ISODate;
  runType: string;
  status: string;
}

/** Core's `/core/legal-entities` lookup. */
export interface LegalEntityRef {
  id: UUID;
  code: string;
  current?: { legalNameVi?: string | null; legalNameEn?: string | null; shortName?: string | null } | null;
}

/** One unknown column of an opening-balance file (`core.import_job.column_mapping`). */
export interface ColumnMappingEntry {
  index: number;
  header: string;
  /** `FIELD:<key>`, `DOCUMENT` or null (not mapped: blocks sign-off and commit). */
  target?: string | null;
  mappedBy?: UUID | null;
  mappedAt?: ISOInstant | null;
}

/** The part of Core's `ImportService.JobView` the mapping screen reads. */
export interface CoreImportJob {
  id: UUID;
  importType: string;
  mode: string;
  status: string;
  legalEntityId?: UUID | null;
  asOfDate?: ISODate | null;
  rowCount: number;
  errorCount: number;
  columnMappings?: ColumnMappingEntry[] | null;
}

export interface CoreImportColumn {
  key: string;
  headerVi: string;
  headerEn: string;
  required: boolean;
}

export interface CoreImportType {
  code: string;
  nameVi: string;
  nameEn: string;
  columns: CoreImportColumn[];
}

export interface ColumnMappingRequest {
  index: number;
  header?: string | null;
  target: string | null;
}

// ------------------------------------------------------------------------------------------------ client

const G = '/saas/golive';
const P = (id: UUID) => `${G}/plans/${id}`;

export const goliveApi = {
  catalogue: (legalEntityId?: UUID | null) => http.get<TemplateView[]>(`${G}/catalogue`, { params: { legalEntityId } }),
  plans: () => http.get<PlanView[]>(`${G}/plans`),
  plan: (id: UUID) => http.get<PlanView>(P(id)),
  createPlan: (body: PlanRequest) => http.post<PlanView>(`${G}/plans`, body),
  updatePlan: (id: UUID, body: PlanRequest) => http.put<PlanView>(P(id), body),
  dashboard: (id: UUID) => http.get<Dashboard>(`${P(id)}/dashboard`),

  controlTotals: (id: UUID) => http.get<ControlTotal[]>(`${P(id)}/control-totals`),
  putControlTotals: (id: UUID, totals: ControlTotalRequest[]) => http.put<ControlTotal[]>(`${P(id)}/control-totals`, totals),

  report: (id: UUID) => http.get<Report>(`${P(id)}/reconciliation`),
  explain: (id: UUID, body: NoteRequest) => http.post<Report>(`${P(id)}/reconciliation/explanations`, body),
  runs: (id: UUID) => http.get<RunView[]>(`${P(id)}/reconciliation-runs`),
  run: (id: UUID, runId: UUID) => http.get<RunView>(`${P(id)}/reconciliation-runs/${runId}`),
  freeze: (id: UUID) => http.post<RunView>(`${P(id)}/reconciliation-runs`),
  sign: (id: UUID, runId: UUID, role: SignRole) => http.post<RunView>(`${P(id)}/reconciliation-runs/${runId}/sign`, { role }),

  adjustments: (id: UUID) => http.get<BatchView[]>(`${P(id)}/adjustments`),
  adjustment: (id: UUID, batchId: UUID) => http.get<BatchView>(`${P(id)}/adjustments/${batchId}`),
  createAdjustment: (id: UUID, body: BatchRequest) => http.post<BatchView>(`${P(id)}/adjustments`, body),
  submitAdjustment: (id: UUID, batchId: UUID) => http.post<BatchView>(`${P(id)}/adjustments/${batchId}/submit`),
  decideAdjustment: (id: UUID, batchId: UUID, body: DecisionRequest) =>
    http.post<BatchView>(`${P(id)}/adjustments/${batchId}/decision`, body),

  comparison: (id: UUID, runId: UUID) => http.get<ComparisonView>(`${P(id)}/comparison/${runId}`),
  comparisonNote: (id: UUID, runId: UUID, body: ComparisonNoteRequest) =>
    http.post<ComparisonView>(`${P(id)}/comparison/${runId}/notes`, body),
  exportComparison: async (id: UUID, runId: UUID) => {
    const { blob, fileName } = await http.download(`${P(id)}/comparison/${runId}/export`);
    saveBlob(blob, fileName ?? `comparison-${runId}.csv`);
  },

  // outside SaaS: lookups and Core's import engine
  legalEntities: () => http.get<LegalEntityRef[]>('/core/legal-entities'),
  comparisonRuns: () => http.get<PayrollRunRef[]>('/payroll/runs', { params: { runType: 'COMPARISON' } }),
  importTypes: () => http.get<CoreImportType[]>('/core/imports/types'),
  importJob: (jobId: UUID) => http.get<CoreImportJob>(`/core/imports/jobs/${jobId}`),
  mapColumns: (jobId: UUID, mappings: ColumnMappingRequest[]) =>
    http.post<CoreImportJob>(`/core/imports/jobs/${jobId}/column-mappings`, mappings),
  downloadTemplate: async (importType: string, lang: 'vi' | 'en') => {
    const { blob, fileName } = await http.download(`/core/imports/types/${importType}/template`, { params: { lang } });
    saveBlob(blob, fileName ?? `${importType}-template.xlsx`);
  },
};

/** `yyyy-MM-dd` → `MM/yyyy`. */
export const monthLabel = (iso?: string | null) => (iso && iso.length >= 7 ? `${iso.slice(5, 7)}/${iso.slice(0, 4)}` : (iso ?? ''));

/** Bilingual server text (`…Vi` / `…En`) in the UI language. */
export const pick = (language: string, vi?: string | null, en?: string | null) =>
  (language.startsWith('en') ? en || vi : vi || en) ?? '';

export function legalEntityLabel(le: LegalEntityRef | undefined, language: string): string {
  if (!le) return '';
  const c = le.current;
  const name = c?.shortName || (language.startsWith('en') ? c?.legalNameEn || c?.legalNameVi : c?.legalNameVi || c?.legalNameEn);
  return name ? `${le.code} – ${name}` : le.code;
}

/** Statuses of Core import jobs that count as loaded. */
export const COMMITTED_JOB = ['COMMITTED', 'PURGED'];
