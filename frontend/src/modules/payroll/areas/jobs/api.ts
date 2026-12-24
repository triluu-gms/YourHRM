import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

const BASE = '/payroll/jobs';

// ------------------------------------------------------------------------------------------------ codes

/** `pay.job_report.outcome`. */
export type JobOutcome = 'OK' | 'INCIDENTS' | 'FAILED';
export const JOB_OUTCOMES: JobOutcome[] = ['OK', 'INCIDENTS', 'FAILED'];

/** `pay.job_report.trigger_type`. */
export type JobTrigger = 'SCHEDULED' | 'MANUAL';

/** `pay.job_report.job_code`: the nightly job, the hourly payslip publication and the monthly residency check. */
export type JobCode = 'NIGHTLY' | 'PAYSLIP_PUBLISH' | 'RESIDENCY_CHECK';
export const JOB_CODES: JobCode[] = ['NIGHTLY', 'PAYSLIP_PUBLISH', 'RESIDENCY_CHECK'];

/** Steps of `PayrollNightlyJob`, in run order. */
export type JobStepCode = 'HOLD_RECONCILIATION' | 'RESULT_ARCHIVE' | 'RETENTION_REVIEW';

/** Drift codes of `HoldReconciliation` (decision P21-01). */
export const INCIDENT_CODES = [
  'MIRROR_NOT_ACTIVE',
  'ATT_HOLD_MISSING',
  'ATT_HOLD_OTHER_RUN',
  'ATT_HOLD_VERSION',
  'PERIOD_CHANGED_NOT_STALE',
  'MIRROR_NOT_CONSUMED',
  'PERIOD_NOT_LOCKED',
  'MIRROR_ACTIVE_ON_IDLE_RUN',
  'PERIOD_STILL_LOCKED',
  'ATT_HOLD_ORPHAN',
] as const;

/** Retention classes of `PayrollRetentionPolicies.CATEGORIES`. */
export const RETENTION_CATEGORIES = [
  'PAYROLL_RESULT',
  'PAYROLL_RETURN',
  'SI_RECORD',
  'BANK_PAYMENT_FILE',
  'GL_JOURNAL',
] as const;

// ------------------------------------------------------------------------------------------------ records

/** One drift of the hold reconciliation. */
export interface HoldIncident {
  code: string;
  runId?: UUID | null;
  runNo?: string | null;
  runStatus?: string | null;
  attPeriodId?: UUID | null;
  employmentId?: UUID | null;
  resultVersion?: number | null;
  detail?: string | null;
}

/** `RESULT_ARCHIVE` item. */
export interface ArchiveItem {
  beforeMonth: ISODate;
  runs: number;
  employees: number;
}

/** `RETENTION_REVIEW` item: a class whose period ended for some records, or is unresolved (kept). */
export interface RetentionItem {
  code: 'RETENTION_ENDED' | 'RETENTION_UNRESOLVED';
  legalEntityId: UUID;
  category: string;
  paramKey: string;
  years?: number | null;
  anchoredBefore?: ISODate | null;
  records?: number | null;
  oldestAnchor?: ISODate | null;
}

/** `PayrollNightlyJob.Step`; `items` depend on the step. */
export interface JobStep {
  step: JobStepCode | string;
  count: number;
  incidents: HoldIncident[];
  items: Record<string, unknown>[];
  failures: string[];
}

/** `PayJobStore.Report`. */
export interface JobReport {
  id: UUID;
  jobCode: string;
  runOn: ISODate;
  triggerType: JobTrigger;
  outcome: JobOutcome;
  incidentCount: number;
  steps: JobStep[];
  startedAt: ISOInstant;
  finishedAt: ISOInstant;
  createdBy?: UUID | null;
}

/** `PayrollNightlyJob.NightlyReport` (the answer of a manual run). */
export interface NightlyReport {
  id: UUID;
  runOn: ISODate;
  trigger: JobTrigger;
  outcome: JobOutcome;
  incidentCount: number;
  steps: JobStep[];
}

export const jobsApi = {
  reports: (job: JobCode, limit?: number) =>
    http.get<JobReport[]>(`${BASE}/reports`, { params: { job, limit } }),
  report: (id: UUID) => http.get<JobReport>(`${BASE}/reports/${id}`),
  runNightly: () => http.post<NightlyReport>(`${BASE}/nightly/run`),
};
