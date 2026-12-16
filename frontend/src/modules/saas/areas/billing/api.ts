import { ApiProblem, http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/**
 * Tenant Owner billing (BR-SAAS-004/005/011/013/014/016/017/020) and the public trial sign-up. Types restate the
 * records of `TenantBillingController`, `PlanChangeService`, `UsageMeteringService`, `InvoiceStore`, `PaymentStore`,
 * `CreditService`, `TrialStore`, `OwnershipTransferStore` and `SignupService` 1:1.
 */
export type Decimal = number | string;

export interface Subscription {
  id: UUID;
  planVersionId: UUID;
  planCode: string;
  planVersion: number;
  billingCycle: 'MONTHLY' | 'QUARTERLY' | 'ANNUAL' | string;
  startDate: ISODate;
  endDate?: ISODate | null;
  committedSeats?: number | null;
  status: string;
}

export interface PlanOption {
  planVersionId: UUID;
  planCode: string;
  nameVi: string;
  nameEn: string;
  version: number;
  modules: string[];
  limits?: string | null;
  supportLevel?: string | null;
  current: boolean;
}

export interface Redemption {
  id: UUID;
  code: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  discountType: string;
  discountValue: Decimal;
  appliesTo: string[];
  stackable: boolean;
}

export interface SubscriptionView {
  tenantId: UUID;
  current?: Subscription | null;
  scheduled?: Subscription | null;
  plans: PlanOption[];
  promotions: Redemption[];
}

export interface QuoteLine {
  itemCode: string;
  description: string;
  quantity: Decimal;
  unitPrice: Decimal;
  amount: Decimal;
  month?: string | null;
}

export interface Quote {
  periodFrom: ISODate;
  periodTo: ISODate;
  lines: QuoteLine[];
  subtotal: Decimal;
  vat: Decimal;
  total: Decimal;
  warnings: string[];
}

/** UPGRADE now; DOWNGRADE / CYCLE_CHANGE at the period end; MIXED adds now and removes at the period end (D-dev1-12). */
export type ChangeMode = 'UPGRADE' | 'DOWNGRADE' | 'MIXED' | 'CYCLE_CHANGE' | 'TRIAL_CONVERSION' | string;

export interface Preview {
  mode: ChangeMode;
  effectiveDate: ISODate;
  fromPlan?: string | null;
  toPlan: string;
  fromCycle?: string | null;
  toCycle: string;
  currentPeriod?: Quote | null;
  changedPeriod?: Quote | null;
  proratedDifference?: Decimal | null;
  monthlyBefore?: Decimal | null;
  monthlyAfter?: Decimal | null;
  reductions: string[];
  reductionsEffectiveDate?: ISODate | null;
}

export interface ChangeInput {
  planVersionId: UUID;
  billingCycle: string;
  committedSeats?: number | null;
}

export interface MetricSummary {
  metric: string;
  gauge: boolean;
  total: Decimal;
  peak: Decimal;
  lastMeasuredOn?: ISODate | null;
  byModule: Record<string, Decimal>;
}

export interface UsageSummary {
  tenantId: UUID;
  month: ISODate;
  metrics: MetricSummary[];
  frozen: boolean;
}

export interface InvoiceRow {
  id: UUID;
  invoiceNo: string;
  kind: string;
  periodFrom?: ISODate | null;
  periodTo?: ISODate | null;
  issueDate?: ISODate | null;
  subtotal: Decimal;
  vat: Decimal;
  total: Decimal;
  status: string;
  dueDate?: ISODate | null;
  paidAmount: Decimal;
  adjustedAmount: Decimal;
  einvoiceSeries?: string | null;
  einvoiceNo?: string | null;
  lookupCode?: string | null;
}

export interface InvoiceLine {
  lineNo: number;
  description: string;
  quantity: Decimal;
  unitPrice: Decimal;
  amount: Decimal;
  vatRate?: Decimal | null;
}

export interface InvoiceView {
  invoice: InvoiceRow;
  balance: Decimal;
  lines: InvoiceLine[];
}

export interface PaymentRow {
  id: UUID;
  invoiceId: UUID;
  invoiceNo?: string | null;
  method: string;
  amount: Decimal;
  status: string;
  checkoutUrl?: string | null;
  createdAt: ISOInstant;
  paidAt?: ISOInstant | null;
}

export interface CreditEntry {
  id: UUID;
  entryType: string;
  source?: string | null;
  amount: Decimal;
  invoiceNo?: string | null;
  note?: string | null;
  createdAt: ISOInstant;
}

export interface CreditView {
  balance: Decimal;
  entries: CreditEntry[];
}

export interface TrialTenant {
  tenantId: UUID;
  campaignCode?: string | null;
  trialEndsOn: ISODate;
  expiredOn?: ISODate | null;
  purgeOn?: ISODate | null;
  convertedAt?: ISOInstant | null;
  sampleBatchId?: UUID | null;
  sampleStatus?: 'UNAVAILABLE' | 'LOADING' | 'LOADED' | 'PARTIAL' | 'FAILED' | 'REMOVED' | string | null;
}

export interface OverdueBanner {
  invoiceNo: string;
  dueDate: ISODate;
  daysOverdue: number;
  balance: Decimal;
  level: 'WARNING' | 'READ_ONLY' | 'LOCKED';
}

export interface Transfer {
  tenantId: UUID;
  id: UUID;
  path: 'OWNER_INITIATED' | 'VENDOR_VERIFIED';
  status: string;
  fromUserId?: UUID | null;
  toUserId: UUID;
  reason: string;
  expiresAt: ISOInstant;
  createdAt: ISOInstant;
  completedAt?: ISOInstant | null;
}

export interface SignupInput {
  email: string;
  phone?: string | null;
  fullName: string;
  companyName: string;
  taxCode: string;
  address?: string | null;
  campaign?: string | null;
  sampleData: boolean;
  locale: string;
}

export interface SignupView {
  signupId: UUID;
  status: 'PENDING_OTP' | 'PENDING_PHONE_OTP' | 'REVIEW' | 'PROVISIONED' | 'REJECTED' | string;
  otpExpiresAt?: ISOInstant | null;
  tenantSlug?: string | null;
}

export interface UserLookup {
  id: UUID;
  login: string;
  displayName?: string | null;
  email?: string | null;
  status: string;
}

const BILLING = '/saas/billing';
const OWN = '/saas/ownership-transfers';

export const billingApi = {
  subscription: () => http.get<SubscriptionView>(`${BILLING}/subscription`),
  preview: (body: ChangeInput) => http.post<Preview>(`${BILLING}/plan-change/preview`, body),
  change: (body: ChangeInput) => http.post<Preview>(`${BILLING}/plan-change`, body),
  redeem: (code: string) => http.post<Redemption>(`${BILLING}/promotions`, { code }),
  usage: (month: string) => http.get<UsageSummary>(`${BILLING}/usage`, { params: { month } }),
  invoices: () => http.get<InvoiceRow[]>(`${BILLING}/invoices`),
  invoice: (id: UUID) => http.get<InvoiceView>(`${BILLING}/invoices/${id}`),
  pay: (id: UUID, returnUrl: string) => http.post<PaymentRow>(`${BILLING}/invoices/${id}/payments`, { returnUrl }),
  payments: () => http.get<PaymentRow[]>(`${BILLING}/payments`),
  credits: () => http.get<CreditView>(`${BILLING}/credits`),
  /** Null (empty body) when the tenant is not a trial. */
  trial: () => http.get<TrialTenant | null>(`${BILLING}/trial`),
  removeSampleData: () => http.delete<TrialTenant>(`${BILLING}/trial/sample-data`),
  overdue: () => http.get<OverdueBanner | null>(`${BILLING}/overdue`),

  transfers: () => http.get<Transfer[]>(OWN),
  startTransfer: (toUserAccountId: UUID, reason: string) => http.post<Transfer>(OWN, { toUserAccountId, reason }),
  cancelTransfer: (id: UUID) => http.post<Transfer>(`${OWN}/${id}/cancel`),
  acceptTransfer: (id: UUID) => http.post<Transfer>(`${OWN}/${id}/accept`),
  /** Active users of the tenant, to pick the new owner (Core's user search). */
  users: (q: string) => http.get<{ items: UserLookup[] }>('/core/users', { params: { q, status: 'ACTIVE', size: 20 } }),
};

export const signupApi = {
  start: (body: SignupInput) => http.post<SignupView>('/public/signup', body),
  resend: (id: UUID) => http.post<SignupView>(`/public/signup/${id}/otp`),
  verify: (id: UUID, code: string, address?: string | null) => http.post<SignupView>(`/public/signup/${id}/verify`, { code, address }),
};

// ------------------------------------------------------------------------------------------------ helpers

export const toNumber = (v: Decimal | null | undefined): number => (v === null || v === undefined || v === '' ? 0 : Number(v));

/** What is still owed: total + adjustments − paid. */
export const balanceOf = (i: InvoiceRow): number => toNumber(i.total) + toNumber(i.adjustedAmount) - toNumber(i.paidAmount);

export const isPayable = (i: InvoiceRow): boolean => ['ISSUED', 'SENT'].includes(i.status) && balanceOf(i) > 0;

/** Whole days from `today` to `day` (negative = past), both ISO dates. */
export function daysUntil(day: ISODate, today: ISODate): number {
  return Math.round((Date.parse(`${day}T00:00:00Z`) - Date.parse(`${today}T00:00:00Z`)) / 86_400_000);
}

/** The server refused until the user signs in again with the second factor (403 `step-up-required`). */
export const needsStepUp = (e: unknown): boolean => e instanceof ApiProblem && e.code === 'step-up-required';
