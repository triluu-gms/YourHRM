import { http, saveBlob, type ISODate, type QueryParams, type UUID } from '@/shared/api';

// ------------------------------------------------------------------------------------------------ reports (PitReportController)

/** `PitLedgerService.ReportRow`. */
export interface ReportRow {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  residency: string;
  method: string;
  familyApplied: boolean;
  dependants: number;
  taxable: number;
  exempt: number;
  insurance: number;
  familyDeduction: number;
  otherDeductions: number;
  assessable: number;
  pit: number;
  borneByEmployer: number;
  runs: number;
}

/** `PitLedgerService.MonthlyReport`. */
export interface MonthlyReport {
  legalEntityId: UUID;
  taxMonth: ISODate;
  rows: ReportRow[];
  taxable: number;
  pit: number;
  headcount: number;
}

/** `PitLedgerService.YtdMonth`. */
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

/** `PitLedgerService.YtdStatement`. */
export interface YtdStatement {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  taxYear: number;
  months: YtdMonth[];
  taxable: number;
  insurance: number;
  familyDeduction: number;
  pit: number;
}

/** `PitLedgerService.RecalcMonth`. */
export interface RecalcMonth {
  taxMonth: ISODate;
  legalEntityId: UUID;
  employmentId: UUID;
  residency: string;
  method: string;
  taxable: number;
  insurance: number;
  withheld: number;
  newResidency: string;
  recalculated: number;
  difference: number;
}

/** `PitLedgerService.Recalculation`: what the year would be under another residency. */
export interface Recalculation {
  personId: UUID;
  taxYear: number;
  residency: string;
  fromMonth?: ISODate | null;
  months: RecalcMonth[];
  withheld: number;
  recalculated: number;
  difference: number;
  notes: string[];
}

/** `TaxCodeCheckService.Problem` / `Check`. */
export interface TaxCodeProblem {
  employmentId: UUID;
  personId: UUID;
  employeeNo: string;
  fullName: string;
  code: string;
  taxCodeLast4?: string | null;
}

export interface TaxCodeCheck {
  legalEntityId: UUID;
  month: ISODate;
  checked: number;
  problems: TaxCodeProblem[];
}

// ------------------------------------------------------------------------------------------------ 05/KK (PitDeclarationController)

export interface Indicator {
  name: string;
  code: string;
  value: number | null;
}

/** `PitDeclarationService.DeclarationView`. Status: GENERATED, EXPORTED, SUBMITTED, CANCELLED. */
export interface PitDeclaration {
  id: UUID;
  legalEntityId: UUID;
  leTaxCode?: string | null;
  taxAuthorityCode?: string | null;
  formCode: string;
  formVersion?: string | null;
  /** MONTH or QUARTER. */
  periodType: string;
  periodStart: ISODate;
  periodEnd: ISODate;
  supplementary: boolean;
  supplementSeq: number;
  status: string;
  headcount?: number | null;
  taxableTotal?: number | null;
  pitTotal?: number | null;
  xmlSha256?: string | null;
  exportedAt?: string | null;
  submissionRef?: string | null;
  indicators: Indicator[];
  notes: string[];
  version: number;
}

// ------------------------------------------------------------------------------------------------ 05/QTT (PitFinalisationController)

export const FINALISATION_STATUSES = ['DRAFT', 'CALCULATED', 'APPROVED', 'EXPORTED', 'SUBMITTED', 'CANCELLED'] as const;

/** `PitFinalisationService.LineView`; `adjustmentStatus` NONE, PENDING, INCLUDED or SETTLED. */
export interface FinalisationLine {
  id: UUID;
  annexCode: string;
  authorised: boolean;
  employmentId?: UUID | null;
  casualPayeeId?: UUID | null;
  employeeNo?: string | null;
  fullName?: string | null;
  nonResident: boolean;
  taxable?: number | null;
  siDeduction?: number | null;
  otherDeduction?: number | null;
  selfMonths: number;
  dependantMonths: number;
  familyDeduction?: number | null;
  assessable?: number | null;
  pitDue?: number | null;
  pitWithheld?: number | null;
  refund?: number | null;
  payable?: number | null;
  dependantId?: UUID | null;
  fromMonth?: string | null;
  toMonth?: string | null;
  relationshipCode?: string | null;
  missingMonths: string[];
  notes: string[];
  adjustmentStatus?: string | null;
  adjustmentRunId?: UUID | null;
  adjustmentNote?: string | null;
  previousRefund?: number | null;
  previousPayable?: number | null;
}

/** `PitFinalisationService.FinalisationView`. */
export interface Finalisation {
  id: UUID;
  legalEntityId: UUID;
  leTaxCode?: string | null;
  taxAuthorityCode?: string | null;
  taxYear: number;
  status: string;
  supplementary: boolean;
  supplementSeq: number;
  calculatedAt?: string | null;
  approvedAt?: string | null;
  employees: number;
  pitDueTotal?: number | null;
  pitWithheldTotal?: number | null;
  refundTotal?: number | null;
  payableTotal?: number | null;
  formVersion?: string | null;
  xmlSha256?: string | null;
  exportedAt?: string | null;
  submissionRef?: string | null;
  lines: FinalisationLine[];
  version: number;
}

/** `PitQttService.ReturnView` with `Pit05Qtt.Reconciliation` against the year's 05/KK returns. */
export interface QttReturn {
  finalisationId: UUID;
  legalEntityId: UUID;
  taxYear: number;
  status: string;
  supplementary: boolean;
  supplementSeq: number;
  formVersion?: string | null;
  indicators: Indicator[];
  reconciliation?: {
    qttTaxable: number;
    kkTaxable: number;
    taxableDifference: number;
    qttPit: number;
    kkPit: number;
    pitDifference: number;
    monthsWithoutReturn: ISODate[];
    matches: boolean;
  } | null;
  returns: { declarationId: UUID; periodStart: ISODate; periodType: string; supplementSeq: number; status: string; taxable: number; pit: number }[];
  notes: string[];
}

export interface AdjustmentBody {
  /** INCLUDED (with the run) or SETTLED (with a note). */
  status: string;
  runId: UUID | null;
  note: string | null;
}

// ------------------------------------------------------------------------------------------------ authorisations

export const AUTH_STATUSES = ['PENDING', 'AUTHORISED', 'DECLINED', 'WITHDRAWN', 'NOT_ELIGIBLE'] as const;
export const OTHER_INCOME = ['NONE', 'CASUAL_WITHHELD_WITHIN_LIMIT', 'OTHER'] as const;

/** `FinalisationAuthService.AuthView`. */
export interface Authorisation {
  id: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  legalEntityId: UUID;
  taxYear: number;
  eligible: boolean;
  reasons: string[];
  asOf?: ISODate | null;
  otherIncomeDeclaration?: string | null;
  override: boolean;
  overrideNote?: string | null;
  status: string;
  signedAt?: string | null;
  signedVia?: string | null;
  version: number;
}

/** `FinalisationAuthService.Evaluation`. */
export interface Evaluation {
  legalEntityId: UUID;
  taxYear: number;
  asOf: ISODate;
  frozen: boolean;
  evaluated: number;
  eligible: number;
  notEligible: number;
  byStatus: Record<string, number>;
}

export interface DecisionBody {
  employmentId: UUID;
  taxYear: number;
  /** AUTHORISE or DECLINE. */
  decision: string;
  otherIncome: string | null;
  stepUpRef: string | null;
}

// ------------------------------------------------------------------------------------------------ 08/CK commitments

/** `PitCommitmentService.CommitmentView`; status VALID, EXCEEDED or REVOKED. */
export interface Commitment {
  id: UUID;
  /** EMPLOYEE or CASUAL. */
  payeeKind: string;
  employmentId?: UUID | null;
  casualPayeeId?: UUID | null;
  taxYear: number;
  estimatedIncome: number;
  hasTaxCode: boolean;
  status: string;
  submittedVia?: string | null;
  submittedAt?: string | null;
  exceededAt?: string | null;
  version: number;
}

export interface CommitmentBody {
  payeeKind: string;
  employmentId: UUID | null;
  casualPayeeId: UUID | null;
  taxYear: number;
  estimatedIncome: number;
  stepUpRef: null;
}

// ------------------------------------------------------------------------------------------------ residency checks

/** `ResidencyCheckService.CheckView`; status OPEN, SENT, ACCEPTED, DISMISSED or NO_ACTION. */
export interface ResidencyCheck {
  id: UUID;
  employmentId: UUID;
  personId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  taxYear: number;
  asOf: ISODate;
  daysInCalendarYear: number;
  windowStart?: ISODate | null;
  daysInWindow?: number | null;
  computedResidency: string;
  computedBasis?: string | null;
  peopleResidency?: string | null;
  mismatch: boolean;
  status: string;
  peopleProposalId?: UUID | null;
  sentAt?: string | null;
  version: number;
}

export interface ResidencyRun {
  legalEntityId: UUID;
  taxYear: number;
  asOf: ISODate;
  checked: number;
  flagged: number;
  checks: ResidencyCheck[];
}

// ------------------------------------------------------------------------------------------------ certificates

/** `PitCertificateService.SeriesView`; status ACTIVE or CLOSED. */
export interface CertificateSeries {
  id: UUID;
  legalEntityId: UUID;
  templateCode: string;
  symbol: string;
  lastNo: number;
  status: string;
  version: number;
}

/** `PitCertificateService.CertificateView`; status ISSUED, REPLACED or CANCELLED. */
export interface Certificate {
  id: UUID;
  seriesId: UUID;
  templateCode: string;
  symbol: string;
  certNo: number;
  number: string;
  legalEntityId: UUID;
  issueDate: ISODate;
  /** EMPLOYEE or CASUAL. */
  recipientKind: string;
  employmentId?: UUID | null;
  employeeNo?: string | null;
  recipientName?: string | null;
  casualPayeeId?: UUID | null;
  taxYear: number;
  fromMonth: ISODate;
  toMonth: ISODate;
  taxable?: number | null;
  siDeduction?: number | null;
  pitWithheld?: number | null;
  residency?: string | null;
  xmlSha256?: string | null;
  pdfDocumentId?: UUID | null;
  signatureStatus?: string | null;
  status: string;
  replacesId?: UUID | null;
  cancelReason?: string | null;
  cancelledAt?: string | null;
  version: number;
}

export interface IssueBody {
  seriesId: UUID;
  recipientKind: string;
  employmentId: UUID | null;
  casualPayeeId: UUID | null;
  taxYear: number;
  fromMonth: ISODate | null;
  toMonth: ISODate | null;
  issueDate: ISODate | null;
  replacesId: UUID | null;
}

/** Core `Documents.DownloadLink`. */
export interface DownloadLink {
  url: string;
  expiresAt?: string | null;
  fileName?: string | null;
}

// ------------------------------------------------------------------------------------------------ casual income

export const ID_DOC_TYPES = ['CCCD', 'PASSPORT'] as const;
export const RESIDENCIES = ['RESIDENT', 'NON_RESIDENT'] as const;

/** `CasualIncomeService.PayeeView`: identifiers come back as their last 4 characters only. */
export interface CasualPayee {
  id: UUID;
  fullName: string;
  idDocType?: string | null;
  nationalIdLast4?: string | null;
  taxCodeLast4?: string | null;
  hasTaxCode: boolean;
  residency: string;
  address?: string | null;
  email?: string | null;
  bankCode?: string | null;
  accountNoLast4?: string | null;
  hrPersonId?: UUID | null;
  /** ACTIVE, INACTIVE or ANONYMISED. */
  status: string;
  version: number;
}

/** `CasualIncomeService.PayeeRequest`; identifiers left null keep their stored value on an update. */
export interface PayeeBody {
  fullName: string;
  idDocType: string | null;
  nationalId: string | null;
  taxCode: string | null;
  residency: string;
  address: string | null;
  email: string | null;
  bankCode: string | null;
  accountNo: string | null;
  hrPersonId: UUID | null;
  status: string | null;
  version: number | null;
}

/** `CasualIncomeService.PaymentView`; status DRAFT, APPROVED, PAID or CANCELLED. */
export interface CasualPayment {
  id: UUID;
  casualPayeeId: UUID;
  payeeName?: string | null;
  legalEntityId: UUID;
  paymentDate: ISODate;
  taxMonth: ISODate;
  contractRef?: string | null;
  description?: string | null;
  grossAmount: number;
  withholdingMethod?: string | null;
  withholdingRate?: number | null;
  pitAmount?: number | null;
  netAmount?: number | null;
  commitmentId?: UUID | null;
  status: string;
  approvedAt?: string | null;
  version: number;
  warnings: string[];
}

export interface PaymentBody {
  casualPayeeId: UUID;
  legalEntityId: UUID;
  paymentDate: ISODate;
  contractRef: string | null;
  description: string | null;
  grossAmount: number;
  costCentreId: UUID | null;
  version: number | null;
}

// ------------------------------------------------------------------------------------------------ calls

async function save(path: string, fallback: string, params?: QueryParams) {
  const { blob, fileName } = await http.download(path, params ? { params } : undefined);
  saveBlob(blob, fileName ?? fallback);
}

export const pitApi = {
  monthly: (legalEntityId: UUID, month: ISODate) => http.get<MonthlyReport>('/payroll/pit/reports/monthly', { params: { legalEntityId, month } }),
  monthlyXlsx: (legalEntityId: UUID, month: ISODate) =>
    save('/payroll/pit/reports/monthly/xlsx', `pit-${month.slice(0, 7)}.xlsx`, { legalEntityId, month }),
  ytd: (employmentId: UUID, taxYear: number) => http.get<YtdStatement>('/payroll/pit/ytd', { params: { employmentId, taxYear } }),
  residencyRecalculation: (p: { personId: UUID; taxYear: number; residency?: string; fromMonth?: ISODate }) =>
    http.get<Recalculation>('/payroll/pit/residency-recalculation', { params: { ...p } }),
  taxCodeCheck: (legalEntityId: UUID, month: ISODate) => http.get<TaxCodeCheck>('/payroll/pit/tax-code-check', { params: { legalEntityId, month } }),

  declarations: (legalEntityId: UUID, taxYear?: number) => http.get<PitDeclaration[]>('/payroll/pit/declarations', { params: { legalEntityId, taxYear } }),
  declaration: (id: UUID) => http.get<PitDeclaration>(`/payroll/pit/declarations/${id}`),
  generateDeclaration: (legalEntityId: UUID, month: ISODate) =>
    http.post<PitDeclaration>('/payroll/pit/declarations/generate', undefined, { params: { legalEntityId, month } }),
  declarationXml: (d: PitDeclaration) => save(`/payroll/pit/declarations/${d.id}/xml`, `05KK_${d.periodStart.slice(0, 7)}.xml`),
  declarationSubmitted: (id: UUID, submissionRef: string | null) =>
    http.post<PitDeclaration>(`/payroll/pit/declarations/${id}/submitted`, { submissionRef }),
  cancelDeclaration: (id: UUID) => http.post<PitDeclaration>(`/payroll/pit/declarations/${id}/cancel`),

  finalisation: (legalEntityId: UUID, taxYear: number) => http.get<Finalisation>('/payroll/pit/finalisations', { params: { legalEntityId, taxYear } }),
  calculateFinalisation: (legalEntityId: UUID, taxYear: number) =>
    http.post<Finalisation>('/payroll/pit/finalisations/calculate', undefined, { params: { legalEntityId, taxYear } }),
  approveFinalisation: (id: UUID) => http.post<Finalisation>(`/payroll/pit/finalisations/${id}/approve`),
  cancelFinalisation: (id: UUID) => http.post<Finalisation>(`/payroll/pit/finalisations/${id}/cancel`),
  adjustLine: (lineId: UUID, body: AdjustmentBody) => http.post<FinalisationLine>(`/payroll/pit/finalisations/lines/${lineId}/adjustment`, body),
  qttReturn: (id: UUID) => http.get<QttReturn>(`/payroll/pit/finalisations/${id}/return`),
  finalisationXml: (f: Finalisation) => save(`/payroll/pit/finalisations/${f.id}/xml`, `05QTT_${f.taxYear}.xml`),
  finalisationSubmitted: (id: UUID, submissionRef: string | null) =>
    http.post<Finalisation>(`/payroll/pit/finalisations/${id}/submitted`, { submissionRef }),

  evaluateAuthorisations: (legalEntityId: UUID, taxYear: number) =>
    http.post<Evaluation>('/payroll/pit/finalisation-authorisations/evaluate', undefined, { params: { legalEntityId, taxYear } }),
  authorisations: (legalEntityId: UUID, taxYear: number, status?: string) =>
    http.get<Authorisation[]>('/payroll/pit/finalisation-authorisations', { params: { legalEntityId, taxYear, status } }),
  decide: (body: DecisionBody) => http.post<Authorisation>('/payroll/pit/finalisation-authorisations', body),
  withdrawAuthorisation: (id: UUID) => http.post<Authorisation>(`/payroll/pit/finalisation-authorisations/${id}/withdraw`),
  overrideAuthorisation: (id: UUID, body: { override: boolean; note: string | null }) =>
    http.post<Authorisation>(`/payroll/pit/finalisation-authorisations/${id}/override`, body),

  commitments: (p: { employmentId?: UUID; casualPayeeId?: UUID; taxYear?: number }) => http.get<Commitment[]>('/payroll/pit/commitments', { params: { ...p } }),
  submitCommitment: (body: CommitmentBody) => http.post<Commitment>('/payroll/pit/commitments', body),
  revokeCommitment: (id: UUID) => http.post<Commitment>(`/payroll/pit/commitments/${id}/revoke`),

  runResidencyChecks: (legalEntityId: UUID, taxYear: number) =>
    http.post<ResidencyRun>('/payroll/pit/residency-checks/run', undefined, { params: { legalEntityId, taxYear } }),
  residencyChecks: (legalEntityId: UUID, taxYear: number) => http.get<ResidencyCheck[]>('/payroll/pit/residency-checks', { params: { legalEntityId, taxYear } }),
  sendResidencyCheck: (id: UUID) => http.post<ResidencyCheck>(`/payroll/pit/residency-checks/${id}/send`),
  dismissResidencyCheck: (id: UUID) => http.post<ResidencyCheck>(`/payroll/pit/residency-checks/${id}/dismiss`),

  series: (legalEntityId: UUID) => http.get<CertificateSeries[]>('/payroll/pit/certificate-series', { params: { legalEntityId } }),
  createSeries: (body: { legalEntityId: UUID; templateCode: string; symbol: string }) => http.post<CertificateSeries>('/payroll/pit/certificate-series', body),
  closeSeries: (id: UUID) => http.post<CertificateSeries>(`/payroll/pit/certificate-series/${id}/close`),
  certificates: (legalEntityId: UUID, taxYear?: number) => http.get<Certificate[]>('/payroll/pit/certificates', { params: { legalEntityId, taxYear } }),
  issueCertificate: (body: IssueBody) => http.post<Certificate>('/payroll/pit/certificates', body),
  cancelCertificate: (id: UUID, reason: string) => http.post<Certificate>(`/payroll/pit/certificates/${id}/cancel`, { reason }),
  certificateXml: (c: Certificate) => save(`/payroll/pit/certificates/${c.id}/xml`, `${c.number}.xml`),
  generateCertificatePdf: (id: UUID) => http.post<Certificate>(`/payroll/pit/certificates/${id}/pdf`),
  certificatePdf: (id: UUID) => http.get<DownloadLink>(`/payroll/pit/certificates/${id}/pdf`),
};

export const casualApi = {
  payees: (p: { name?: string; status?: string }) => http.get<CasualPayee[]>('/payroll/casual/payees', { params: { ...p } }),
  createPayee: (body: PayeeBody) => http.post<CasualPayee>('/payroll/casual/payees', body),
  updatePayee: (id: UUID, body: PayeeBody) => http.put<CasualPayee>(`/payroll/casual/payees/${id}`, body),
  payments: (p: { casualPayeeId?: UUID; legalEntityId?: UUID; fromMonth?: ISODate; toMonth?: ISODate }) =>
    http.get<CasualPayment[]>('/payroll/casual/payments', { params: { ...p } }),
  createPayment: (body: PaymentBody) => http.post<CasualPayment>('/payroll/casual/payments', body),
  updatePayment: (id: UUID, body: PaymentBody) => http.put<CasualPayment>(`/payroll/casual/payments/${id}`, body),
  approvePayment: (p: CasualPayment) => http.post<CasualPayment>(`/payroll/casual/payments/${p.id}/approve`, { version: p.version }),
  paidPayment: (p: CasualPayment) => http.post<CasualPayment>(`/payroll/casual/payments/${p.id}/paid`, { version: p.version }),
  cancelPayment: (p: CasualPayment) => http.post<CasualPayment>(`/payroll/casual/payments/${p.id}/cancel`, { version: p.version }),
};
