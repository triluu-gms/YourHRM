import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Go-live of payroll (EP-PAY-12/13): opening balance reconciliation and sign-off (US-PAY-106/108), golden pack
 * verification of a draft legal pack (US-PAY-120) and retention of payroll records (US-PAY-113). Types restate
 * `OpeningReportService`, `ComparisonElementService`, `PayrollGoldenPack` and `PayrollRetentionPolicies`.
 */

/** Core import types that load the payroll opening balances; the loads go through Core's import centre. */
export const OPENING_IMPORT_TYPES = ['OB_YTD_PAYROLL', 'OB_SI_HISTORY', 'OB_LOAN'] as const;

// ------------------------------------------------------------------------------------------------ opening balances

/** One control total: `source` is YTD, SI or LOAN, `month` the first day of the month. */
export interface OpeningTotal {
  month: string;
  source: string;
  code: string;
  amount: number | string;
}

/** Issues are `MISSING_MONTH:<yyyy-mm-dd>` or `SI_MISMATCH:<yyyy-mm-dd>:<SI|HI|UI>`. */
export interface EmployeeIssues {
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  issues: string[];
}

export interface OpeningSignoff {
  id: UUID;
  totalsSha256: string;
  issueCount: number;
  note?: string | null;
  signedBy?: UUID | null;
  signedAt: ISOInstant;
}

export interface OpeningReport {
  legalEntityId: UUID;
  taxYear: number;
  goLiveMonth: ISODate;
  /** The first approved REGULAR run's period: the opening balances are locked from then on. */
  lockedSince?: ISODate | null;
  totals: OpeningTotal[];
  employees: EmployeeIssues[];
  issueCount: number;
  totalsSha256: string;
  signoff?: OpeningSignoff | null;
}

export interface OpeningSignoffBody {
  legalEntityId: UUID;
  goLiveMonth: ISODate;
  acceptDifferences: boolean;
  note?: string | null;
}

/** Element codes of a COMPARISON run and the mapping of the customer's register columns to them. */
export interface ComparisonElements {
  legalEntityId: UUID;
  elements: string[];
  mapping: Record<string, string>;
  unknownTargets: string[];
}

// ------------------------------------------------------------------------------------------------ golden pack

export const VERDICTS = ['FAIL', 'AFFECTED', 'DISPUTED_RAN', 'PASS', 'PENDING', 'SKIPPED_KERNEL'] as const;
export const DECISIONS = ['APPROVED', 'REJECTED'] as const;

export interface GoldenFinding {
  scenarioId: string;
  area?: string | null;
  title?: string | null;
  verdict: string;
  blocking: boolean;
  error?: string | null;
  differences: string[];
  legalChanged: string[];
}

export interface GoldenSignoff {
  decision: string;
  consultant: string;
  note?: string | null;
  signedBy?: UUID | null;
  signedAt: ISOInstant;
}

export interface Verification {
  id: UUID;
  legalPackVersion: number;
  goldenPackVersion: string;
  kernelVersion: string;
  blocking: boolean;
  deterministic: boolean;
  counts: Record<string, number>;
  findings: GoldenFinding[];
  reportSha256: string;
  report?: string | null;
  verifiedBy?: UUID | null;
  verifiedAt: ISOInstant;
  signoff?: GoldenSignoff | null;
  current: boolean;
}

/** Restates `Verification.publishable()`, which the server does not serialise. */
export const publishable = (v: Verification) => v.current && !v.blocking && v.signoff?.decision === 'APPROVED';

/** A dated value of a draft parameter: in effect from `from` (null: from the beginning). */
export interface DatedValue {
  from?: ISODate | null;
  value: unknown;
}

export interface VerifyBody {
  legalPackVersion: number;
  values: Record<string, DatedValue[]>;
}

export interface GoldenSignoffBody {
  decision: string;
  consultant: string;
  note?: string | null;
}

// ------------------------------------------------------------------------------------------------ retention

/** `anchor` RECORD_DATE or EMPLOYMENT_END; `action` RETAIN or ARCHIVE; `years` null = unresolved (kept). */
export interface RetentionPolicy {
  category: string;
  paramKey: string;
  years?: number | null;
  resolved: boolean;
  anchor: string;
  action: string;
  archiveAfterMonths?: number | null;
  descriptionVi: string;
  descriptionEn: string;
}

export interface ArchiveResult {
  beforeMonth: ISODate;
  runs: number;
  employees: number;
}

/** Hot result lines are archived after this many months (D-03, `PayrollRetentionService.ARCHIVE_AFTER_MONTHS`). */
export const ARCHIVE_AFTER_MONTHS = 36;

const OB = '/payroll/opening-balances';
const GOLDEN = '/payroll/golden-pack/verifications';

export const goLiveApi = {
  openingReport: (legalEntityId: UUID, goLiveMonth: ISODate) =>
    http.get<OpeningReport>(`${OB}/report`, { params: { legalEntityId, goLiveMonth } }),
  signOffOpening: (body: OpeningSignoffBody) => http.post<OpeningReport>(`${OB}/sign-off`, body),
  comparisonElements: (legalEntityId: UUID) => http.get<ComparisonElements>(`${OB}/comparison-elements`, { params: { legalEntityId } }),

  verify: (body: VerifyBody) => http.post<Verification>(GOLDEN, body),
  latestVerification: (legalPackVersion: number) => http.get<Verification>(`${GOLDEN}/${legalPackVersion}`),
  signOffGolden: (legalPackVersion: number, body: GoldenSignoffBody) =>
    http.post<Verification>(`${GOLDEN}/${legalPackVersion}/sign-off`, body),

  policies: (params: { legalEntityId?: UUID; asOf?: ISODate }) => http.get<RetentionPolicy[]>('/payroll/retention/policies', { params: { ...params } }),
  archive: (beforeMonth?: ISODate | null) => http.post<ArchiveResult>('/payroll/retention/archive', { beforeMonth: beforeMonth ?? null }),
};
