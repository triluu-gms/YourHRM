import { http, type ISODate, type UUID } from '@/shared/api';
import type { Diagnostic } from '../api';

/** Types restate `FormulaIdeService` records (BR-PAY-006). */

export interface TrialBody {
  employmentId: UUID;
  payPeriodId: UUID;
  expression?: string | null;
  versionId?: UUID | null;
  ignoreTimesheet?: boolean;
}

/** A value the formula read: ELEMENT, PARAM, ATTENDANCE, INPUT, EMPLOYEE, YTD, LOOKUP, BANDS. */
export interface TrialRead {
  kind: string;
  code: string;
  value: unknown;
}

export interface ComponentEffect {
  code: string;
  name: string;
  before: number;
  after: number;
}

export interface Totals {
  gross: number;
  employeeInsurance: number;
  employerInsurance: number;
  taxableIncome: number;
  familyDeduction: number;
  assessable: number;
  pit: number;
  deductions: number;
  net: number;
}

export interface TrialLine {
  code: string;
  name: string;
  kind: string;
  segmentFrom?: ISODate | null;
  segmentTo?: ISODate | null;
  amount?: number | null;
}

export interface Trial {
  formulaId: UUID;
  formulaCode: string;
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  periodStart: ISODate;
  periodEnd: ISODate;
  expression: string;
  ok: boolean;
  type?: string | null;
  errors: Diagnostic[];
  value?: unknown;
  evaluationError?: string | null;
  reads: TrialRead[];
  components: ComponentEffect[];
  before?: Totals | null;
  after?: Totals | null;
  lines: TrialLine[];
  exceptions: { code: string; severity: string; message: string }[];
  notes: string[];
  /** PAY-P2-09: calculation segments of the period (a mid-period salary change splits it). */
  segments?: number;
  multiSegment?: boolean;
}

export interface DiffLine {
  op: 'EQUAL' | 'REMOVED' | 'ADDED';
  oldLine?: number | null;
  newLine?: number | null;
  text: string;
}

export interface Compare {
  formulaId: UUID;
  fromVersionId: UUID;
  fromVersionNo?: number | null;
  toVersionId?: UUID | null;
  toVersionNo?: number | null;
  added: number;
  removed: number;
  identical: boolean;
  lines: DiffLine[];
}

export const formulaIdeApi = {
  trial: (formulaId: UUID, body: TrialBody) => http.post<Trial>(`/payroll/formulas/${formulaId}/trial`, body),
  compare: (formulaId: UUID, from: UUID, to: UUID) =>
    http.get<Compare>(`/payroll/formulas/${formulaId}/compare`, { params: { from, to } }),
  compareText: (formulaId: UUID, fromVersionId: UUID, toText: string) =>
    http.post<Compare>(`/payroll/formulas/${formulaId}/compare`, { fromVersionId, toText }),
};
