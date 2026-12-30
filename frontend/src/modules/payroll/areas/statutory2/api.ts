import { http, type ISODate, type UUID } from '@/shared/api';
import type { Certificate } from '../pit/api';

// ------------------------------------------------------------------------------------------------ SI retro (BR-PAY-048)

/** `SiRetroService.AdjustmentView`; status DETECTED, CONFIRMED, DECLARED or DISMISSED. */
export interface SiRetroAdjustment {
  id: UUID;
  legalEntityId: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  originMonth: ISODate;
  insuranceType: string;
  cause: string;
  oldBasis: number;
  newBasis: number;
  eeDelta: number;
  erDelta: number;
  dueDate?: ISODate | null;
  interestAsOf?: ISODate | null;
  lateDays?: number | null;
  interestRate?: number | null;
  interestAmount?: number | null;
  declarationMonth?: ISODate | null;
  declaredDeclarationId?: UUID | null;
  status: string;
  note?: string | null;
  version: number;
}

/** `SiRetroService.Summary`. */
export interface SiRetroSummary {
  legalEntityId: UUID;
  declarationMonth: ISODate;
  adjustments: number;
  eeDelta: number;
  erDelta: number;
  interest: number;
}

export interface SiRetroDetectResult {
  detected: number;
  notes: string[];
  adjustments: SiRetroAdjustment[];
}

/** Body of POST /si-retro-adjustments (a late increase or manual correction). */
export interface SiRetroCreateBody {
  employmentId: UUID;
  originMonth: ISODate;
  insuranceTypes: string[];
  newBasis: number;
  cause: string;
  declarationMonth: ISODate;
  asOf?: ISODate | null;
  note?: string | null;
}

// ------------------------------------------------------------------------------------------------ SI debt (BR-PAY-049)

/** `SiLiability.Month`. */
export interface SiLiabilityMonth {
  month: ISODate;
  payableEmployee: number;
  payableEmployer: number;
  payable: number;
  paid: number;
  outstanding: number;
  dueDate?: ISODate | null;
  lateDays: number;
  interest: number;
  retroInterest: number;
  employeeArrears: number;
  /** PAID, PARTIAL, UNPAID, OVERPAID or NONE. */
  status: string;
}

/** `SiDebtService.Report`. */
export interface SiDebtReport {
  legalEntityId: UUID;
  fromMonth: ISODate;
  toMonth: ISODate;
  asOf: ISODate;
  months: SiLiabilityMonth[];
  payable: number;
  paid: number;
  outstanding: number;
  interest: number;
  retroInterest: number;
  employeeArrears: number;
  notes: string[];
}

/** `SiDebtStore.Payment`; status ACTIVE or CANCELLED. */
export interface SiPayment {
  id: UUID;
  legalEntityId: UUID;
  contributionMonth: ISODate;
  paidOn: ISODate;
  amount: number;
  reference?: string | null;
  note?: string | null;
  status: string;
  cancelReason?: string | null;
  version: number;
}

export interface SiPaymentBody {
  legalEntityId: UUID;
  contributionMonth: ISODate;
  paidOn: ISODate;
  amount: number;
  reference?: string | null;
  note?: string | null;
}

/** `SiDebtService.DebtView`; status OPEN, RECOVERED or WAIVED. */
export interface SiEmployeeDebt {
  id: UUID;
  legalEntityId: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  originMonth: ISODate;
  owed: number;
  recovered: number;
  remaining: number;
  status: string;
  source: string;
  sourceRunId?: UUID | null;
  note?: string | null;
  version: number;
}

// ------------------------------------------------------------------------------------------------ prior income (BR-PAY-063)

/** `PriorIncomeService.IncomeView`; sourceKind GROUP_ENTITY or EXTERNAL; status ACTIVE or CANCELLED. */
export interface PriorIncome {
  id: UUID;
  legalEntityId: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  taxYear: number;
  sourceKind: string;
  sourceLegalEntityId?: UUID | null;
  sourceEmployerName?: string | null;
  sourceEmployerMst?: string | null;
  fromMonth: ISODate;
  toMonth: ISODate;
  taxable: number;
  insurance: number;
  otherDeductions: number;
  pitWithheld: number;
  certificateRef?: string | null;
  status: string;
  cancelReason?: string | null;
  note?: string | null;
  version: number;
}

export interface PriorIncomeCreateBody {
  employmentId: UUID;
  taxYear: number;
  sourceEmployerName: string;
  sourceEmployerMst?: string | null;
  fromMonth: ISODate;
  toMonth: ISODate;
  taxable: number;
  insurance: number;
  otherDeductions: number;
  pitWithheld: number;
  certificateRef?: string | null;
  note?: string | null;
}

export interface PriorIncomePullBody {
  employmentId: UUID;
  taxYear: number;
  sourceLegalEntityId: UUID;
  note?: string | null;
}

// ------------------------------------------------------------------------------------------------ PIT retro (BR-PAY-064)

/** PAYMENT_MONTH (default) or ORIGIN_MONTH. */
export const PIT_RETRO_MODES = ['PAYMENT_MONTH', 'ORIGIN_MONTH'] as const;

export interface PitRetroSetting {
  id: UUID;
  legalEntityId: UUID;
  mode: string;
  effectiveFrom: ISODate;
  note?: string | null;
  createdAt?: string | null;
}

/** `PitRetroService.SettingsView`. */
export interface PitRetroSettings {
  legalEntityId: UUID;
  currentMode?: string | null;
  asOfMonth?: ISODate | null;
  history: PitRetroSetting[];
}

export interface PitRetroRecalc {
  id: UUID;
  runId: UUID;
  runStatus: string;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  originMonth: ISODate;
  paymentMonth: ISODate;
  residency: string;
  baseTaxable: number;
  taxableDelta: number;
  originalTax: number;
  recalculatedTax: number;
  taxDelta: number;
}

/** `PitRetroService.Report`. */
export interface PitRetroReport {
  legalEntityId: UUID;
  fromMonth: ISODate;
  toMonth: ISODate;
  rows: PitRetroRecalc[];
  taxableDelta: number;
  taxDelta: number;
}

// ------------------------------------------------------------------------------------------------ PIT signing (BR-PAY-059 P2)

export interface PitSignature {
  id: UUID;
  certificateId: UUID;
  /** PENDING, SIGNED, FAILED or CANCELLED. */
  status: string;
  provider: string;
  providerRef?: string | null;
  xmlSha256: string;
  signedSha256?: string | null;
  signedDocumentId?: UUID | null;
  signerSubject?: string | null;
  signedAt?: string | null;
  message?: string | null;
  createdAt: string;
  /** SoD rule(s) broken at WARN level: the issuer signed its own certificate (PAY-P2-23). */
  sodWarning?: string | null;
}

export interface PitTransmission {
  id: UUID;
  certificateId: UUID;
  signId?: UUID | null;
  /** ISSUE or CANCEL. */
  kind: string;
  /** SENT, ACCEPTED or REJECTED. */
  status: string;
  gateway: string;
  reference?: string | null;
  message?: string | null;
  sentAt: string;
  answeredAt?: string | null;
}

/** `PitSignService.CertificateSignView`. */
export interface CertificateSignState {
  certificateId: UUID;
  number: string;
  certificateStatus: string;
  signatureStatus: string;
  signerAvailable: boolean;
  gatewayAvailable: boolean;
  signatures: PitSignature[];
  transmissions: PitTransmission[];
  /**
   * Server notes of the last action, e.g. `replaced-cancel: <no> SENT` (the CANCEL notice of the replaced certificate
   * sent first, PAY-P2-22) or `replacement-not-sent: ...` (that notice was rejected).
   */
  notes?: string[];
}

export interface SignOverviewRow {
  certificateId: UUID;
  signStatus?: string | null;
  signMessage?: string | null;
  transmissionKind?: string | null;
  transmissionStatus?: string | null;
  transmissionMessage?: string | null;
}

/** `PitSignBatchService.Item`: one certificate step that did something or failed. */
export interface SignBatchItem {
  certificateId: UUID;
  number: string;
  action: 'refresh' | 'sign' | 'transmit';
  outcome: string;
  error?: string | null;
}

/** `PitSignBatchService.BatchResult`; `counts` keys are `<action>.done` / `<action>.failed`. */
export interface SignBatchResult {
  legalEntityId: UUID;
  taxYear?: number | null;
  certificates: number;
  remaining: number;
  counts: Record<string, number>;
  items: SignBatchItem[];
}

/** `PitSignService.Overview`. */
export interface SignOverview {
  legalEntityId: UUID;
  signerAvailable: boolean;
  gatewayAvailable: boolean;
  rows: SignOverviewRow[];
}

export const statutory2Api = {
  // BR-PAY-048
  siRetroList: (legalEntityId: UUID, declarationMonth?: ISODate, status?: string) =>
    http.get<SiRetroAdjustment[]>('/payroll/si-retro-adjustments', { params: { legalEntityId, declarationMonth, status } }),
  siRetroSummary: (legalEntityId: UUID, declarationMonth: ISODate) =>
    http.get<SiRetroSummary>('/payroll/si-retro-adjustments/summary', { params: { legalEntityId, declarationMonth } }),
  siRetroDetect: (body: { legalEntityId: UUID; declarationMonth: ISODate; asOf?: ISODate | null }) =>
    http.post<SiRetroDetectResult>('/payroll/si-retro-adjustments/detect', body),
  siRetroCreate: (body: SiRetroCreateBody) => http.post<SiRetroAdjustment[]>('/payroll/si-retro-adjustments', body),
  siRetroConfirm: ({ id, declarationMonth, version }: { id: UUID; declarationMonth?: ISODate | null; version: number }) =>
    http.post<SiRetroAdjustment>(`/payroll/si-retro-adjustments/${id}/confirm`, { declarationMonth, version }),
  siRetroDismiss: ({ id, reason, version }: { id: UUID; reason: string; version: number }) =>
    http.post<SiRetroAdjustment>(`/payroll/si-retro-adjustments/${id}/dismiss`, { reason, version }),
  // BR-PAY-049
  siDebtReport: (legalEntityId: UUID, fromMonth: ISODate, toMonth: ISODate) =>
    http.get<SiDebtReport>('/payroll/si-debts/report', { params: { legalEntityId, fromMonth, toMonth } }),
  siPayments: (legalEntityId: UUID, fromMonth: ISODate, toMonth: ISODate) =>
    http.get<SiPayment[]>('/payroll/si-debts/payments', { params: { legalEntityId, fromMonth, toMonth } }),
  siPaymentRecord: (body: SiPaymentBody) => http.post<SiPayment>('/payroll/si-debts/payments', body),
  siPaymentCancel: ({ id, reason, version }: { id: UUID; reason: string; version: number }) =>
    http.post<SiPayment>(`/payroll/si-debts/payments/${id}/cancel`, { reason, version }),
  siEmployeeDebts: (legalEntityId: UUID, status?: string) =>
    http.get<SiEmployeeDebt[]>('/payroll/si-debts/employees', { params: { legalEntityId, status } }),
  siDebtWaive: ({ id, reason, version }: { id: UUID; reason: string; version: number }) =>
    http.post<SiEmployeeDebt>(`/payroll/si-debts/employees/${id}/waive`, { reason, version }),
  // BR-PAY-063
  priorIncomes: (legalEntityId: UUID, taxYear?: number) =>
    http.get<PriorIncome[]>('/payroll/pit/prior-income', { params: { legalEntityId, taxYear } }),
  priorIncomeCreate: (body: PriorIncomeCreateBody) => http.post<PriorIncome>('/payroll/pit/prior-income', body),
  priorIncomePull: (body: PriorIncomePullBody) => http.post<PriorIncome>('/payroll/pit/prior-income/pull', body),
  priorIncomeCancel: ({ id, reason, version }: { id: UUID; reason: string; version: number }) =>
    http.post<PriorIncome>(`/payroll/pit/prior-income/${id}/cancel`, { reason, version }),
  // BR-PAY-064
  pitRetroSettings: (legalEntityId: UUID, asOfMonth?: ISODate) =>
    http.get<PitRetroSettings>('/payroll/pit/retro/settings', { params: { legalEntityId, asOfMonth } }),
  pitRetroSet: (body: { legalEntityId: UUID; mode: string; effectiveFrom: ISODate; note?: string | null }) =>
    http.post<PitRetroSettings>('/payroll/pit/retro/settings', body),
  pitRetroReport: (legalEntityId: UUID, fromMonth: ISODate, toMonth: ISODate) =>
    http.get<PitRetroReport>('/payroll/pit/retro/recalculations', { params: { legalEntityId, fromMonth, toMonth } }),
  // BR-PAY-059 P2
  signOverview: (legalEntityId: UUID) => http.get<SignOverview>('/payroll/pit/sign', { params: { legalEntityId } }),
  /** The certificates to sign and send (`pay.pit.view`; issuing needs `pay.pit.declaration`, PAY-P2-23). */
  signCertificates: (legalEntityId: UUID, taxYear: number) =>
    http.get<Certificate[]>('/payroll/pit/sign/certificates', { params: { legalEntityId, taxYear } }),
  signState: (certificateId: UUID) => http.get<CertificateSignState>(`/payroll/pit/sign/certificates/${certificateId}`),
  sign: (certificateId: UUID) => http.post<CertificateSignState>(`/payroll/pit/sign/certificates/${certificateId}`),
  /** Refresh, sign and send every certificate of a legal entity and tax year (BR-PAY-059, P2C). */
  signBatch: (b: { legalEntityId: UUID; taxYear: number; actions: Array<'refresh' | 'sign' | 'transmit'> }) =>
    http.post<SignBatchResult>('/payroll/pit/sign/batch', b),
  transmit: (certificateId: UUID) => http.post<CertificateSignState>(`/payroll/pit/sign/certificates/${certificateId}/transmit`),
  refreshSign: (signId: UUID) => http.post<CertificateSignState>(`/payroll/pit/sign/requests/${signId}/refresh`),
  cancelSign: (signId: UUID) => http.post<CertificateSignState>(`/payroll/pit/sign/requests/${signId}/cancel`),
  refreshTransmission: (transmissionId: UUID) =>
    http.post<CertificateSignState>(`/payroll/pit/sign/transmissions/${transmissionId}/refresh`),
};
