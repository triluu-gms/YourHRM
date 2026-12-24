import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** Types restate `LoanService` / `DeductionOrderService` records, `LoanStore` rows and `LoanBalances.Summary` (US-PAY-089..092). */

export const LOAN_TYPES = ['LOAN', 'SALARY_ADVANCE', 'CASH_ADVANCE'] as const;
export type LoanStatus = 'DRAFT' | 'PENDING_APPROVAL' | 'ACTIVE' | 'PAUSED' | 'SETTLED' | 'WRITTEN_OFF' | 'CANCELLED';
export const LOAN_STATUSES: LoanStatus[] = ['DRAFT', 'PENDING_APPROVAL', 'ACTIVE', 'PAUSED', 'SETTLED', 'WRITTEN_OFF', 'CANCELLED'];

/** SCHEDULED | DEDUCTED | PARTIAL | SKIPPED | CARRIED | WAIVED. */
export interface Instalment {
  id: UUID;
  loanId: UUID;
  installmentNo: number;
  dueMonth: ISODate;
  principal: number;
  deducted: number;
  status: string;
  runId?: UUID | null;
  version: number;
}

/** DISBURSEMENT, DEDUCTION, REPAYMENT, WRITE_OFF… */
export interface LoanTxn {
  id: UUID;
  loanId: UUID;
  type: string;
  date: ISODate;
  periodMonth?: ISODate | null;
  amount: number;
  outstandingAfter: number;
  runId?: UUID | null;
  note?: string | null;
  createdAt: ISOInstant;
}

/** `LoanService.LoanView`; the list leaves `schedule` / `transactions` empty. */
export interface Loan {
  id: UUID;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  legalEntityId: UUID;
  loanNo: string;
  loanType: string;
  principal: number;
  outstanding: number;
  installmentCount?: number | null;
  installmentAmount?: number | null;
  startMonth: ISODate;
  status: LoanStatus;
  componentCode?: string | null;
  pausedFrom?: ISODate | null;
  pauseReason?: string | null;
  note?: string | null;
  source?: string | null;
  workflowInstanceId?: UUID | null;
  disbursedAt?: ISODate | null;
  settledAt?: ISODate | null;
  version: number;
  schedule?: Instalment[] | null;
  transactions?: LoanTxn[] | null;
}

export interface LoanBalance {
  loanId: UUID;
  loanNo: string;
  loanType: string;
  status: string;
  principal: number;
  outstanding: number;
  nextDueMonth?: ISODate | null;
  nextInstalment?: number | null;
}

/** `totalOutstanding` = Σ outstanding of the ACTIVE and PAUSED loans. */
export interface BalanceSummary {
  employmentId: UUID;
  totalOutstanding: number;
  loans: LoanBalance[];
}

export interface CreateLoanBody {
  employmentId: UUID;
  loanType: string;
  loanNo?: string | null;
  principal: number;
  installmentCount?: number | null;
  installmentAmount?: number | null;
  startMonth: ISODate;
  componentCode?: string | null;
  note?: string | null;
}

// ------------------------------------------------------------------------------------------------ deduction orders

export const ORDER_TYPES = ['COURT_ORDER', 'DAMAGE_COMPENSATION', 'STATUTORY', 'ADVANCE', 'LOAN', 'OTHER'] as const;
export const ORDER_STATUSES = ['ACTIVE', 'PAUSED', 'COMPLETED', 'CANCELLED'] as const;

/** `DeductionStore.Order`. */
export interface DeductionOrder {
  id: UUID;
  employmentId: UUID;
  legalEntityId: UUID;
  orderType: string;
  componentId: UUID;
  componentCode: string;
  componentName?: string | null;
  amountType: 'FIXED' | 'PERCENT';
  amount?: number | null;
  pct?: number | null;
  capPct?: number | null;
  totalAmount?: number | null;
  recoveredAmount: number;
  carriedAmount: number;
  priority: number;
  fromMonth: ISODate;
  toMonth?: ISODate | null;
  sourceType: string;
  sourceRefId?: UUID | null;
  referenceNo?: string | null;
  note?: string | null;
  status: string;
  employeeNo?: string | null;
  fullName?: string | null;
  version: number;
}

export interface Recovery {
  id: UUID;
  orderId: UUID;
  runId: UUID;
  employmentId: UUID;
  periodMonth: ISODate;
  due: number;
  recovered: number;
  carried: number;
  reason?: string | null;
  reversed: boolean;
}

export interface OrderView {
  order: DeductionOrder;
  recoveries: Recovery[];
}

/** `DeductionOrderService.OrderRequest`. */
export interface OrderBody {
  employmentId?: UUID | null;
  orderType?: string | null;
  componentCode?: string | null;
  amountType: 'FIXED' | 'PERCENT';
  amount?: number | null;
  pct?: number | null;
  capPct?: number | null;
  totalAmount?: number | null;
  priority?: number | null;
  fromMonth?: ISODate | null;
  toMonth?: ISODate | null;
  sourceType?: string | null;
  referenceNo?: string | null;
  note?: string | null;
  version?: number | null;
}

export type OrderAction = 'PAUSE' | 'RESUME' | 'CANCEL';

export interface LoanFilter {
  legalEntityId?: UUID;
  employmentId?: UUID;
  status?: string;
}

export const loansApi = {
  list: (f: LoanFilter) => http.get<Loan[]>('/payroll/loans', { params: { ...f } }),
  get: (id: UUID) => http.get<Loan>(`/payroll/loans/${id}`),
  balance: (employmentId: UUID) => http.get<BalanceSummary>('/payroll/loans/balance', { params: { employmentId } }),
  create: (body: CreateLoanBody) => http.post<Loan>('/payroll/loans', body),
  submit: (id: UUID, version: number) => http.post<Loan>(`/payroll/loans/${id}/submit`, undefined, { params: { version } }),
  cancel: (id: UUID, version: number) => http.post<Loan>(`/payroll/loans/${id}/cancel`, undefined, { params: { version } }),
  pause: (id: UUID, body: { fromMonth: ISODate; reason: string; version: number }) => http.post<Loan>(`/payroll/loans/${id}/pause`, body),
  resume: (id: UUID, body: { fromMonth: ISODate; version: number }) => http.post<Loan>(`/payroll/loans/${id}/resume`, body),
  repay: (id: UUID, body: { amount: number; date: ISODate; note?: string | null; version: number }) => http.post<Loan>(`/payroll/loans/${id}/repayments`, body),
  writeOff: (id: UUID, body: { reason: string; version: number }) => http.post<Loan>(`/payroll/loans/${id}/write-off`, body),

  orders: (f: LoanFilter) => http.get<DeductionOrder[]>('/payroll/deduction-orders', { params: { ...f } }),
  order: (id: UUID) => http.get<OrderView>(`/payroll/deduction-orders/${id}`),
  createOrder: (body: OrderBody) => http.post<OrderView>('/payroll/deduction-orders', body),
  updateOrder: (id: UUID, body: OrderBody) => http.put<OrderView>(`/payroll/deduction-orders/${id}`, body),
  actOrder: (id: UUID, action: OrderAction, version: number) => http.post<OrderView>(`/payroll/deduction-orders/${id}/${action}`, undefined, { params: { version } }),
  // BR-PAY-091 P2 (Dev4 pay-p2)
  interest: (id: UUID) => http.get<LoanInterestView>(`/payroll/loans/${id}/interest`),
  setInterest: (id: UUID, body: InterestTermBody) => http.put<LoanInterestView>(`/payroll/loans/${id}/interest`, body),
  removeInterest: (id: UUID) => http.delete<void>(`/payroll/loans/${id}/interest`),
};

// ===================================================================== interest (BR-PAY-091 P2, Dev4 pay-p2)

export const INTEREST_METHODS = ['REDUCING', 'FLAT'] as const;

export interface InterestTermBody {
  method: string;
  annualRatePct: number;
  benchmarkRatePct?: number | null;
  componentCode: string;
}

/** `LoanInterestStore.Row`: due month = the principal instalment's. */
export interface InterestRow {
  id: UUID;
  installmentNo: number;
  dueMonth: ISODate;
  interest: number;
  paid: number;
  benefit: number;
  status: string;
}

/** `LoanInterestService.InterestView`; `method` null = interest-free. Benefit is information only [verify-legal]. */
export interface LoanInterestView {
  loanId: UUID;
  method?: string | null;
  annualRatePct?: number | null;
  benchmarkRatePct?: number | null;
  componentCode?: string | null;
  totalInterest: number;
  paidInterest: number;
  openInterest: number;
  totalBenefit: number;
  schedule: InterestRow[];
  /** PAY-P2-28: recalculations after a partial early repayment of a REDUCING loan (absent from older servers). */
  reschedules?: InterestReschedule[];
}

/** `LoanInterestStore.Reschedule`: interest of the recalculated instalments before / after. */
export interface InterestReschedule {
  id: UUID;
  reason: string;
  repaymentAmount: number;
  repaymentDate: ISODate;
  fromMonth: ISODate;
  interestBefore: number;
  interestAfter: number;
}
