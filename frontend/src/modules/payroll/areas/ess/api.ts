import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import type { DownloadLink } from '../../common';
import type { Payslip } from '../payslips/api';
import type { Loan } from '../loans/api';

/**
 * The employee's own payroll pages (SELF scope; every call names one of the caller's employments): payslips and the
 * payslip password / channel (`PayslipSelfController`), PIT (`PitSelfController`, the ESS parts of
 * `PitCommitmentController` and `FinalisationAuthController`) and loans (`LoanController#mine`).
 */

/** `PayslipPasswordService.PreferenceView`: the password itself is never returned. */
export interface PayslipPreference {
  employmentId: UUID;
  passwordSet: boolean;
  passwordSetAt?: ISOInstant | null;
  /** EMAIL_PDF (default) or ESS_ONLY. */
  channel: string;
}

export const CHANNELS = ['EMAIL_PDF', 'ESS_ONLY'] as const;
export const PASSWORD_MIN_LENGTH = 8;

/** `PitCertificateService.CertificateView` (the fields shown to the employee). */
export interface PitCertificate {
  id: UUID;
  number: string;
  symbol?: string | null;
  issueDate: ISODate;
  taxYear: number;
  fromMonth: ISODate;
  toMonth: ISODate;
  taxable: number;
  siDeduction: number;
  pitWithheld: number;
  residency?: string | null;
  pdfDocumentId?: UUID | null;
  status: string;
}

export interface YtdMonth {
  taxMonth: ISODate;
  source: string;
  taxable: number;
  insurance: number;
  familyDeduction: number;
  otherDeductions: number;
  assessable: number;
  pit: number;
}

/** `PitSelfService.IncomeSummary`: the year-to-date statement and, once approved, the employer's finalisation. */
export interface IncomeSummary {
  statement: {
    employmentId: UUID;
    taxYear: number;
    months: YtdMonth[];
    taxable: number;
    insurance: number;
    familyDeduction: number;
    pit: number;
  };
  finalisation?: {
    authorised: boolean;
    pitDue: number;
    pitWithheld: number;
    refund: number;
    payable: number;
    adjustmentStatus?: string | null;
  } | null;
}

export interface DependantDeductions {
  employmentId: UUID;
  taxYear: number;
  months: { taxMonth: ISODate; familyApplied: boolean; dependants: number; selfDeduction: number; dependantDeduction: number }[];
  selfDeduction: number;
  dependantDeduction: number;
  claims: { dependantId: UUID; relationshipCode: string; fromMonth: ISODate; toMonth?: ISODate | null; reasonCode?: string | null }[];
}

/** `PitCommitmentService.CommitmentView` (08/CK-TNCN). */
export interface Commitment {
  id: UUID;
  taxYear: number;
  estimatedIncome: number;
  hasTaxCode: boolean;
  /** VALID, REVOKED or EXCEEDED. */
  status: string;
  submittedVia: string;
  submittedAt?: ISOInstant | null;
  exceededAt?: ISOInstant | null;
  version: number;
}

/** `FinalisationAuthService.AuthView`: eligibility with its reasons and the authorisation status. */
export interface FinalisationAuth {
  id?: UUID | null;
  employmentId: UUID;
  taxYear: number;
  eligible: boolean;
  reasons: string[];
  asOf?: ISODate | null;
  otherIncomeDeclaration?: string | null;
  /** PENDING, AUTHORISED, DECLINED, WITHDRAWN or NOT_ELIGIBLE. */
  status: string;
  signedAt?: ISOInstant | null;
  signedVia?: string | null;
  version: number;
}

export const OTHER_INCOME = ['NONE', 'CASUAL_WITHHELD_WITHIN_LIMIT', 'OTHER'] as const;

export const essApi = {
  payslips: (employmentId: UUID) => http.get<Payslip[]>('/payroll/payslips/ess', { params: { employmentId } }),
  payslip: (id: UUID) => http.get<Payslip>(`/payroll/payslips/ess/${id}`),
  payslipPdf: (id: UUID) => http.get<DownloadLink>(`/payroll/payslips/ess/${id}/pdf`),
  preference: (employmentId: UUID) => http.get<PayslipPreference>('/payroll/payslips/ess/preference', { params: { employmentId } }),
  setChannel: (employmentId: UUID, channel: string) => http.put<PayslipPreference>('/payroll/payslips/ess/preference', { employmentId, channel }),
  setPassword: (employmentId: UUID, password: string) => http.put<PayslipPreference>('/payroll/payslips/ess/password', { employmentId, password }),
  resetPassword: (employmentId: UUID) => http.delete<PayslipPreference>('/payroll/payslips/ess/password', { params: { employmentId } }),

  certificates: (employmentId: UUID) => http.get<PitCertificate[]>('/payroll/pit/ess/certificates', { params: { employmentId } }),
  certificatePdf: (id: UUID) => http.get<DownloadLink>(`/payroll/pit/ess/certificates/${id}/pdf`),
  incomeSummary: (employmentId: UUID, taxYear: number) => http.get<IncomeSummary>('/payroll/pit/ess/income-summary', { params: { employmentId, taxYear } }),
  dependantDeductions: (employmentId: UUID, taxYear: number) =>
    http.get<DependantDeductions>('/payroll/pit/ess/dependant-deductions', { params: { employmentId, taxYear } }),
  commitments: (employmentId: UUID, taxYear?: number) => http.get<Commitment[]>('/payroll/pit/ess/commitments', { params: { employmentId, taxYear } }),
  submitCommitment: (body: { employmentId: UUID; taxYear: number; estimatedIncome: number }) => http.post<Commitment>('/payroll/pit/ess/commitments', body),
  finalisation: (employmentId: UUID, taxYear: number) => http.get<FinalisationAuth>('/payroll/pit/ess/finalisation-authorisation', { params: { employmentId, taxYear } }),
  decideFinalisation: (body: { employmentId: UUID; taxYear: number; decision: 'AUTHORISE' | 'DECLINE'; otherIncome?: string | null }) =>
    http.post<FinalisationAuth>('/payroll/pit/ess/finalisation-authorisation', body),
  withdrawFinalisation: (employmentId: UUID, taxYear: number) =>
    http.post<FinalisationAuth>('/payroll/pit/ess/finalisation-authorisation/withdraw', undefined, { params: { employmentId, taxYear } }),

  loans: (employmentId: UUID) => http.get<Loan[]>('/payroll/ess/loans', { params: { employmentId } }),
};
