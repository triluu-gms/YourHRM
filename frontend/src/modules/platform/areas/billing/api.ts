import type { ISODate, ISOInstant, QueryParams, UUID } from '@/shared/api';
import { platformHttp as http } from '../console/session';

/**
 * Operator back-office API of the commercial & billing slice (EP-SAAS-10, BR-SAAS-004/005/006/010/011/013–017/020).
 * Types restate the backend records 1:1: `CatalogueService` / `CatalogueStore` (plans, price books, promo codes),
 * `InvoiceStore` / `InvoiceService` / `EInvoiceDispatcher` / `EInvoiceSeriesStore` (invoices, e-invoices),
 * `PaymentStore` / `PaymentService` / `CreditService` (payments, reconciliation, credit balance), `DunningService`,
 * `TrialStore` / `SignupService` (trial campaigns, sign-ups) and `OwnershipTransferStore` (ownership transfers).
 */
export type Decimal = number | string;

const B = '/platform/billing';

// ------------------------------------------------------------------------------------------------ catalogue

export interface Plan {
  id: UUID;
  code: string;
  nameVi: string;
  nameEn: string;
  description?: string | null;
  active: boolean;
}

export interface PlanVersion {
  id: UUID;
  planId: UUID;
  planCode: string;
  version: number;
  status: 'DRAFT' | 'PUBLISHED' | 'RETIRED' | string;
  modules: string;
  features?: string | null;
  limits?: string | null;
  supportLevel?: string | null;
  notes?: string | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  publishedAt?: ISOInstant | null;
  publishedBy?: UUID | null;
  subscriptions: number;
}

export interface PlanView {
  plan: Plan;
  versions: PlanVersion[];
}

export interface PriceBook {
  id: UUID;
  code: string;
  name: string;
  currency: string;
  /** No default (D-dev1-02): an invoice of a book without a VAT category cannot be issued. */
  vatCategory?: string | null;
  vatRate?: Decimal | null;
  quarterlyDiscountRate?: Decimal | null;
  annualDiscountRate?: Decimal | null;
  isDefault: boolean;
  status: string;
  validFrom: ISODate;
  validTo?: ISODate | null;
  publishedAt?: ISOInstant | null;
}

export type DiscountType = 'PERCENT' | 'AMOUNT' | 'FREE_MONTHS';

export interface PromoCode {
  id: UUID;
  code: string;
  description?: string | null;
  discountType: DiscountType | string;
  discountValue: Decimal;
  appliesTo: string[];
  durationMonths?: number | null;
  maxRedemptions?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  active: boolean;
  redemptions: number;
  /** D-dev1-05: a non-stackable code is not combined with other discounts (the larger one applies). */
  stackable: boolean;
}

export interface PromoInput {
  code: string;
  description?: string | null;
  discountType: string;
  discountValue: number;
  appliesTo: string[];
  durationMonths?: number | null;
  maxRedemptions?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  stackable: boolean;
}

// ------------------------------------------------------------------------------------------------ invoices

export interface InvoiceRow {
  tenantId: UUID;
  id: UUID;
  invoiceNo: string;
  kind: 'REGULAR' | 'ADJUSTMENT' | 'REPLACEMENT' | string;
  adjustsInvoiceId?: UUID | null;
  replacesInvoiceId?: UUID | null;
  billingCycle?: string | null;
  issueDate?: ISODate | null;
  periodFrom?: ISODate | null;
  periodTo?: ISODate | null;
  subtotal: Decimal;
  vat: Decimal;
  total: Decimal;
  currency: string;
  status: string;
  buyerTaxCode?: string | null;
  buyerName?: string | null;
  vatCategory?: string | null;
  dueDate?: ISODate | null;
  paidAmount: Decimal;
  adjustedAmount: Decimal;
  paidAt?: ISOInstant | null;
  reason?: string | null;
  issuedAt?: ISOInstant | null;
  einvoiceStatus?: string | null;
  einvoiceSeries?: string | null;
  einvoiceNo?: string | null;
  lookupCode?: string | null;
  einvoiceError?: string | null;
  warnings?: string | null;
  createdAt?: ISOInstant | null;
}

export interface InvoiceLine {
  lineNo: number;
  itemCode: string;
  description: string;
  quantity: Decimal;
  unitPrice: Decimal;
  amount: Decimal;
  vatRate?: Decimal | null;
  vatCategory?: string | null;
  vatAmount?: Decimal | null;
  serviceMonth?: string | null;
}

export interface InvoiceView {
  invoice: InvoiceRow;
  balance: Decimal;
  lines: InvoiceLine[];
}

export interface DispatchReport {
  pending: number;
  issued: number;
  failed: number;
}

export interface SeriesRow {
  id: UUID;
  sellerTaxCode: string;
  year: number;
  templateNo: string;
  series: string;
  withTaxAuthorityCode: boolean;
  provider?: string | null;
  active: boolean;
}

export interface SeriesInput {
  sellerTaxCode: string;
  year: number;
  templateNo: string;
  series: string;
  withTaxAuthorityCode: boolean;
  provider?: string | null;
}

export interface DunningEvent {
  invoiceId: UUID;
  stepDay: number;
  action: string;
  daysOverdue: number;
  outcome?: string | null;
  detail?: string | null;
  occurredAt: ISOInstant;
}

// ------------------------------------------------------------------------------------------------ payments

export interface PaymentRow {
  tenantId: UUID;
  id: UUID;
  invoiceId: UUID;
  invoiceNo?: string | null;
  method: string;
  provider?: string | null;
  providerTxnId?: string | null;
  amount: Decimal;
  status: string;
  checkoutUrl?: string | null;
  reference?: string | null;
  failure?: string | null;
  createdAt: ISOInstant;
  paidAt?: ISOInstant | null;
}

export interface StatementLine {
  id: UUID;
  statementRef: string;
  bankTxnRef: string;
  valueDate: ISODate;
  amount: Decimal;
  content?: string | null;
  status: 'UNMATCHED' | 'MATCHED' | 'IGNORED' | string;
  tenantId?: UUID | null;
  invoiceId?: UUID | null;
  paymentId?: UUID | null;
  note?: string | null;
  matchedAt?: ISOInstant | null;
  createdAt: ISOInstant;
}

export interface CreditEntry {
  tenantId: UUID;
  id: UUID;
  entryType: 'CREDIT' | 'APPLIED' | 'REFUND' | string;
  source?: string | null;
  amount: Decimal;
  invoiceId?: UUID | null;
  invoiceNo?: string | null;
  paymentId?: UUID | null;
  note?: string | null;
  createdAt: ISOInstant;
}

export interface CreditView {
  balance: Decimal;
  entries: CreditEntry[];
}

// ------------------------------------------------------------------------------------------------ trial & sign-up

export interface Campaign {
  id: UUID;
  code: string;
  name: string;
  planVersionId: UUID;
  trialDays: number;
  employeeLimit?: number | null;
  purgeAfterDays: number;
  isDefault: boolean;
  active: boolean;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
}

export interface CampaignInput {
  code: string;
  name: string;
  planVersionId: UUID;
  trialDays: number;
  employeeLimit?: number | null;
  purgeAfterDays: number;
  isDefault: boolean;
  active: boolean;
  validFrom?: ISODate | null;
  validTo?: ISODate | null;
}

export interface SignupRow {
  id: UUID;
  email: string;
  phone?: string | null;
  fullName: string;
  companyName: string;
  taxCode: string;
  campaignCode?: string | null;
  sampleData: boolean;
  status: string;
  duplicateReason?: string | null;
  duplicateTenantId?: UUID | null;
  tenantId?: UUID | null;
  error?: string | null;
  createdAt: ISOInstant;
  verifiedAt?: ISOInstant | null;
}

export interface SignupView {
  signupId: UUID;
  status: string;
  otpExpiresAt?: ISOInstant | null;
  tenantSlug?: string | null;
}

// ------------------------------------------------------------------------------------------------ ownership

export interface Transfer {
  tenantId: UUID;
  id: UUID;
  path: 'OWNER_INITIATED' | 'VENDOR_VERIFIED';
  status: string;
  fromUserId?: UUID | null;
  fromIdentityId?: UUID | null;
  toUserId: UUID;
  toIdentityId?: UUID | null;
  reason: string;
  evidenceRef?: string | null;
  requestedByUser?: UUID | null;
  requestedByOperator?: UUID | null;
  decidedByOperator?: UUID | null;
  decisionNote?: string | null;
  expiresAt: ISOInstant;
  createdAt: ISOInstant;
  decidedAt?: ISOInstant | null;
  completedAt?: ISOInstant | null;
}

export interface TransferRequest {
  toUserAccountId: UUID;
  reason: string;
  evidenceRef: string;
}

export interface RunReport {
  periodFrom: ISODate;
  drafts: number;
  skipped: number;
  errors: string[];
}

export interface DunningReport {
  day: ISODate;
  tenants: number;
  steps: number;
  errors: string[];
}

export interface CorrectionInput {
  reason: string;
  lines: { itemCode: string; description: string; quantity: number; unitPrice: number; amount: number }[];
}

export interface StatementInput {
  statementRef: string;
  lines: { bankTxnRef: string; valueDate: ISODate; amount: number; content?: string | null }[];
}

export interface ImportReport {
  statementRef: string;
  imported: number;
  duplicates: number;
  matched: number;
  unmatched: number;
}

/**
 * Bank statement lines pasted as `reference;yyyy-mm-dd;amount;content`, one per line (`,` also separates). Returns the
 * lines and the 1-based numbers of the lines that could not be read.
 */
export function parseStatement(text: string): { lines: StatementInput['lines']; bad: number[] } {
  const lines: StatementInput['lines'] = [];
  const bad: number[] = [];
  text.split(/\r?\n/).forEach((raw, i) => {
    if (!raw.trim()) return;
    const [ref, date, amount, ...rest] = raw.split(/[;\t]/).map((x) => x.trim());
    const n = Number((amount ?? '').replace(/[.\s]/g, '').replace(',', '.'));
    if (!ref || !/^\d{4}-\d{2}-\d{2}$/.test(date ?? '') || !Number.isFinite(n) || n <= 0) {
      bad.push(i + 1);
      return;
    }
    lines.push({ bankTxnRef: ref, valueDate: date as ISODate, amount: n, content: rest.join(' ') || null });
  });
  return { lines, bad };
}

// ------------------------------------------------------------------------------------------------ calls

const q = (params: QueryParams) => ({ params });

export const billingApi = {
  plans: () => http.get<PlanView[]>(`${B}/catalogue/plans`),
  publishVersion: (id: UUID) => http.post<PlanVersion>(`${B}/catalogue/plan-versions/${id}/publish`),
  priceBooks: () => http.get<PriceBook[]>(`${B}/catalogue/price-books`),
  publishBook: (id: UUID) => http.post<PriceBook>(`${B}/catalogue/price-books/${id}/publish`),
  promoCodes: () => http.get<PromoCode[]>(`${B}/catalogue/promo-codes`),
  createPromo: (body: PromoInput) => http.post<PromoCode>(`${B}/catalogue/promo-codes`, body),
  setPromoActive: (code: string, active: boolean) =>
    http.post<PromoCode>(`${B}/catalogue/promo-codes/${encodeURIComponent(code)}/active`, { active }),

  invoices: (f: { tenantId?: UUID; status?: string; limit?: number }) => http.get<InvoiceRow[]>(`${B}/invoices`, q(f)),
  invoice: (tenantId: UUID, id: UUID) => http.get<InvoiceView>(`${B}/tenants/${tenantId}/invoices/${id}`),
  /** D-dev1-08: an operator approves the draft; the e-invoice is then issued by the provider (job with retry). */
  issue: (tenantId: UUID, id: UUID) => http.post<InvoiceView>(`${B}/tenants/${tenantId}/invoices/${id}/issue`),
  deleteDraft: (tenantId: UUID, id: UUID) => http.delete(`${B}/tenants/${tenantId}/invoices/${id}`),
  dispatch: () => http.post<DispatchReport>(`${B}/einvoice-dispatch`),
  series: () => http.get<SeriesRow[]>(`${B}/einvoice-series`),
  saveSeries: (body: SeriesInput) => http.put<SeriesRow[]>(`${B}/einvoice-series`, body),
  dunning: (tenantId: UUID) => http.get<DunningEvent[]>(`${B}/tenants/${tenantId}/dunning`),
  invoiceRun: (day?: ISODate) => http.post<RunReport>(`${B}/invoice-runs`, day ? { day } : {}),
  dunningRun: (day?: ISODate) => http.post<DunningReport>(`${B}/dunning-runs`, day ? { day } : {}),
  adjust: (tenantId: UUID, id: UUID, body: CorrectionInput) => http.post<InvoiceView>(`${B}/tenants/${tenantId}/invoices/${id}/adjustments`, body),
  manualPayment: (tenantId: UUID, id: UUID, amount: number, reference: string) =>
    http.post<PaymentRow>(`${B}/tenants/${tenantId}/invoices/${id}/payments`, { amount, reference }),
  importStatement: (body: StatementInput) => http.post<ImportReport>(`${B}/reconciliation/statements`, body),

  payments: (f: { tenantId?: UUID; status?: string; limit?: number }) => http.get<PaymentRow[]>(`${B}/payments`, q(f)),
  statementLines: (status?: string) => http.get<StatementLine[]>(`${B}/reconciliation/lines`, q({ status })),
  match: (lineId: UUID, body: { tenantId: UUID; invoiceId: UUID; note?: string | null }) =>
    http.post<StatementLine>(`${B}/reconciliation/lines/${lineId}/match`, body),
  ignore: (lineId: UUID, note: string) => http.post<StatementLine>(`${B}/reconciliation/lines/${lineId}/ignore`, { note }),
  credits: (tenantId: UUID) => http.get<CreditView>(`${B}/tenants/${tenantId}/credits`),
  refund: (tenantId: UUID, amount: number, reason: string) =>
    http.post<CreditView>(`${B}/tenants/${tenantId}/credits/refunds`, { amount, reason }),

  campaigns: () => http.get<Campaign[]>(`${B}/trial-campaigns`),
  saveCampaign: (body: CampaignInput) => http.put<Campaign>(`${B}/trial-campaigns`, body),
  signups: (status?: string) => http.get<SignupRow[]>(`${B}/signups`, q({ status })),
  approveSignup: (id: UUID) => http.post<SignupView>(`${B}/signups/${id}/approve`),
  rejectSignup: (id: UUID, reason: string) => http.post<SignupView>(`${B}/signups/${id}/reject`, { reason }),

  transfers: (tenantId?: UUID) => http.get<Transfer[]>(`${B}/ownership-transfers`, q({ tenantId })),
  requestTransfer: (tenantId: UUID, body: TransferRequest) =>
    http.post<Transfer>(`${B}/tenants/${tenantId}/ownership-transfers`, body),
  approveTransfer: (tenantId: UUID, id: UUID) => http.post<Transfer>(`${B}/tenants/${tenantId}/ownership-transfers/${id}/approve`),
  rejectTransfer: (tenantId: UUID, id: UUID, note: string) =>
    http.post<Transfer>(`${B}/tenants/${tenantId}/ownership-transfers/${id}/reject`, { note }),
};

// ------------------------------------------------------------------------------------------------ helpers

export const toNumber = (v: Decimal | null | undefined): number => (v === null || v === undefined || v === '' ? 0 : Number(v));

/** What is still owed: total + adjustments − paid (negative = credit), as `InvoiceRow.balance()`. */
export const balanceOf = (i: InvoiceRow): number => toNumber(i.total) + toNumber(i.adjustedAmount) - toNumber(i.paidAmount);

/**
 * The previous regular invoice of the same tenant (the period just before), to show the change the approver checks
 * before issuing (D-dev1-08).
 */
export function previousInvoice(invoice: InvoiceRow, all: InvoiceRow[]): InvoiceRow | undefined {
  const from = invoice.periodFrom ?? '';
  return all
    .filter((i) => i.tenantId === invoice.tenantId && i.id !== invoice.id && i.kind === 'REGULAR' && (i.periodFrom ?? '') < from)
    .filter((i) => i.status !== 'DRAFT' && i.status !== 'CANCELLED')
    .sort((a, b) => (b.periodFrom ?? '').localeCompare(a.periodFrom ?? ''))[0];
}

/** Change of the total against the previous invoice: amount and percent (null when there is no previous one). */
export function totalDelta(invoice: InvoiceRow, previous: InvoiceRow | undefined): { amount: number; percent: number | null } | null {
  if (!previous) return null;
  const before = toNumber(previous.total);
  const amount = toNumber(invoice.total) - before;
  return { amount, percent: before === 0 ? null : Math.round((amount / before) * 1000) / 10 };
}
