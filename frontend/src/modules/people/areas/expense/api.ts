import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

export const ADVANCE_STATUSES = ['DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED', 'PAID', 'SETTLED', 'DEDUCTION_REQUESTED', 'CANCELLED'] as const;
export const CLAIM_STATUSES = ['DRAFT', 'SUBMITTED', 'APPROVED', 'REJECTED', 'CANCELLED'] as const;

/** `CashAdvanceService.AdvanceView`. */
export interface AdvanceView {
  id: UUID;
  advanceNo: string;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  businessTripId?: UUID | null;
  purpose: string;
  amount: number;
  currencyCode: string;
  settleByDate: ISODate;
  deductionConsent: boolean;
  status: string;
  paidDate?: ISODate | null;
  settledAmount: number;
  returnedAmount: number;
  openAmount: number;
  overdue: boolean;
  deductionAmount?: number | null;
  deductionReason?: string | null;
  version: number;
}

/** `CashAdvanceService.AdvanceInput`. */
export interface AdvanceInput {
  employmentId?: UUID | null;
  purpose: string;
  amount: number;
  currencyCode?: string;
  neededDate?: ISODate | null;
  settleByDate?: ISODate | null;
  businessTripId?: UUID | null;
  deductionConsent?: boolean;
  note?: string | null;
}

/** `ExpenseClaimService.LineView` (fields used here). */
export interface LineView {
  id: UUID;
  lineNo: number;
  expenseTypeCode: string;
  expenseTypeName: string;
  expenseDate: ISODate;
  amount: number;
  overLimit: boolean;
  route: string;
  offsetAmount: number;
  reimbursementStatus: string;
}

/** `ExpenseClaimService.ClaimView`. */
export interface ClaimView {
  id: UUID;
  claimNo: string;
  employmentId: UUID;
  employeeNo: string;
  employeeName: string;
  title: string;
  businessTripId?: UUID | null;
  cashAdvanceNo?: string | null;
  currencyCode: string;
  totalAmount: number;
  advanceOffsetAmount: number;
  payableAmount: number;
  receivableAmount: number;
  status: string;
  submittedAt?: ISOInstant | null;
  version: number;
  lines: LineView[];
}

/** `ExpenseExportService.PendingLine` (fields used here). */
export interface PendingLine {
  lineId: UUID;
  claimNo: string;
  employeeNo: string;
  employeeName: string;
  expenseDate: ISODate;
  expenseTypeCode: string;
  glAccountCode?: string | null;
  invoiceNo?: string | null;
  sellerTaxCode?: string | null;
  reimbursedAmount: number;
  currencyCode: string;
}

/** `ExpenseExportService.BatchView`. */
export interface BatchView {
  id: UUID;
  batchNo: string;
  legalEntityId?: UUID | null;
  lineCount: number;
  totalAmount: number;
  currencyCode: string;
  exportedAt: ISOInstant;
}

/** `ExpenseConfigService.TypeView` (fields used here). */
export interface TypeView {
  id: UUID;
  code: string;
  name: string;
  receiptRequired: boolean;
  vatInvoiceRequired: boolean;
  businessTripRequired: boolean;
}

/** `BusinessTripProjection.TripView` (T&A trip, read only). */
export interface TripView {
  id: UUID;
  startDate: ISODate;
  endDate: ISODate;
  destination?: string | null;
  overseas: boolean;
  status: string;
  days: number;
}

/** `ExpenseClaimService.LineInput`. */
export interface LineInput {
  expenseTypeId: UUID;
  expenseDate: ISODate;
  description?: string | null;
  quantity?: number | null;
  amount: number;
  invoiceNo?: string | null;
  invoiceDate?: ISODate | null;
  sellerTaxCode?: string | null;
  overLimitReason?: string | null;
}

/** `ExpenseClaimService.ClaimInput`. */
export interface ClaimInput {
  title: string;
  businessTripId?: UUID | null;
  cashAdvanceId?: UUID | null;
  lines: LineInput[];
}

const qs = (params: Record<string, string | undefined | null>) => {
  const p = new URLSearchParams();
  Object.entries(params).forEach(([k, v]) => v && p.set(k, v));
  const s = p.toString();
  return s ? `?${s}` : '';
};

export const expenseApi = {
  advances: (status?: string, overdue?: boolean) =>
    http.get<AdvanceView[]>(`/people/cash-advances${qs({ status, overdue: overdue ? 'true' : undefined })}`),
  pay: (id: UUID, paidDate: ISODate, reference: string | undefined, version: number) =>
    http.post<AdvanceView>(`/people/cash-advances/${id}/pay`, { paidDate, reference, version }),
  requestOverdueDeductions: () => http.post<AdvanceView[]>('/people/cash-advances/overdue/request-deductions', {}),
  claims: (status?: string) => http.get<ClaimView[]>(`/people/expense-claims${qs({ status })}`),
  pending: () => http.get<PendingLine[]>('/people/expense-exports/pending'),
  batches: () => http.get<BatchView[]>('/people/expense-exports'),
  export: (legalEntityId?: UUID | null) => http.post<BatchView>('/people/expense-exports', { legalEntityId }),
  batchFile: (id: UUID) => http.download(`/people/expense-exports/${id}/file`),
  myAdvances: () => http.get<AdvanceView[]>('/people/me/cash-advances'),
  createMyAdvance: (body: AdvanceInput) => http.post<AdvanceView>('/people/me/cash-advances', body),
  submitMyAdvance: (id: UUID, version: number) => http.post<AdvanceView>(`/people/me/cash-advances/${id}/submit`, { version }),
  myClaims: () => http.get<ClaimView[]>('/people/me/expense-claims'),
  myTypes: () => http.get<TypeView[]>('/people/me/expense-types'),
  myTrips: () => http.get<TripView[]>('/people/me/business-trips'),
  createMyClaim: (body: ClaimInput) => http.post<ClaimView>('/people/me/expense-claims', body),
  submitMyClaim: (id: UUID, version: number) => http.post<ClaimView>(`/people/me/expense-claims/${id}/submit`, { version }),
};
