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

// ---------------------------------------------------------------- configuration (BR-PPL-110/112), Dev2 p2c

export const EXPENSE_CATEGORIES = ['TRAVEL', 'ACCOMMODATION', 'PER_DIEM', 'MEAL', 'TRANSPORT', 'TRAINING', 'OTHER'] as const;
export const REIMBURSEMENT_ROUTES = ['FINANCE_EXPORT', 'PAYROLL'] as const;
export const TRIP_SCOPES = ['ANY', 'DOMESTIC', 'OVERSEAS'] as const;
export const LIMIT_BASES = ['PER_ITEM', 'PER_DAY', 'PER_TRIP', 'PER_MONTH'] as const;
export const ENFORCEMENTS = ['WARN', 'BLOCK'] as const;

/** `ExpenseConfigService.TypeView` (all fields). */
export interface ExpenseTypeConfig {
  id: UUID;
  code: string;
  name: string;
  category: string;
  receiptRequired: boolean;
  vatInvoiceRequired: boolean;
  taxable: boolean;
  reimbursementRoute: string;
  payComponentCode?: string | null;
  glAccountCode?: string | null;
  businessTripRequired: boolean;
  active: boolean;
  version: number;
}

/** `ExpenseConfigService.TypeInput`; the code is fixed after creation. */
export interface ExpenseTypeInput {
  code?: string;
  name: string;
  category: string;
  receiptRequired: boolean;
  vatInvoiceRequired: boolean;
  taxable: boolean;
  reimbursementRoute: string;
  payComponentCode?: string | null;
  glAccountCode?: string | null;
  businessTripRequired: boolean;
  active: boolean;
  version?: number;
}

/** `ExpenseConfigService.LimitView`. */
export interface ExpenseLimitView {
  id: UUID;
  expenseTypeId: UUID;
  expenseTypeCode: string;
  legalEntityId?: UUID | null;
  gradeId?: UUID | null;
  tripScope: string;
  basis: string;
  limitAmount: number;
  currencyCode: string;
  enforcement: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version: number;
}

/** `ExpenseConfigService.LimitInput`; the type is fixed after creation. */
export interface ExpenseLimitInput {
  expenseTypeId: UUID;
  legalEntityId?: UUID | null;
  gradeId?: UUID | null;
  tripScope: string;
  basis: string;
  limitAmount: number;
  currencyCode?: string;
  enforcement: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version?: number;
}

export const expenseConfigApi = {
  types: () => http.get<ExpenseTypeConfig[]>('/people/expense-types'),
  createType: (body: ExpenseTypeInput) => http.post<ExpenseTypeConfig>('/people/expense-types', body),
  updateType: (id: UUID, body: ExpenseTypeInput) => http.put<ExpenseTypeConfig>(`/people/expense-types/${id}`, body),
  limits: (expenseTypeId?: UUID) => http.get<ExpenseLimitView[]>(`/people/expense-limits${qs({ expenseTypeId })}`),
  createLimit: (body: ExpenseLimitInput) => http.post<ExpenseLimitView>('/people/expense-limits', body),
  updateLimit: (id: UUID, body: ExpenseLimitInput) => http.put<ExpenseLimitView>(`/people/expense-limits/${id}`, body),
  deleteLimit: (id: UUID) => http.delete<void>(`/people/expense-limits/${id}`),
};
