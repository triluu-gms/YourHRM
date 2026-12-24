import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';
import type { DownloadLink } from '../../common';

/**
 * Types restate `PayslipService` / `PayslipDelivery` / `PayslipPrinting` / `PayslipPasswordService` records and the
 * `PayslipContent` document (format `pay.payslip/1`). Money is a JSON number (BigDecimal), shown via `formatMoney`.
 */

export type PayslipStatus = 'PENDING' | 'PUBLISHED' | 'WITHDRAWN' | 'SUPERSEDED';
export const PAYSLIP_STATUSES: PayslipStatus[] = ['PENDING', 'PUBLISHED', 'SUPERSEDED', 'WITHDRAWN'];

export interface PayslipLine {
  code: string;
  nameVi: string;
  nameEn?: string | null;
  /** OT category or other detail. */
  detail?: string | null;
  quantity?: number | null;
  rate?: number | null;
  amount: number;
  /** Origin month of a retro line. */
  retroOf?: ISODate | null;
}

/** EARNINGS, ALLOWANCES, OVERTIME, RETRO, INSURANCE, TRADE_UNION, PIT, DEDUCTIONS or EMPLOYER. */
export interface PayslipSection {
  code: string;
  nameVi: string;
  nameEn?: string | null;
  lines: PayslipLine[];
  total: number;
}

export interface PayslipContent {
  format: string;
  header: {
    employeeNo: string;
    fullName: string;
    periodMonth: ISODate;
    payDate?: ISODate | null;
    runNo: string;
    runType: string;
    currencyCode: string;
    paidDays?: number | null;
  };
  sections: PayslipSection[];
  totals: {
    gross: number;
    insurance: number;
    tradeUnion: number;
    pit: number;
    deductions: number;
    net: number;
    employerContributions: number;
  };
  ytd?: { taxYear: number; gross: number; taxable: number; insurance: number; pit: number; net: number } | null;
  /** FE-BUG-033: days usable at issue (T&A balance minus pending); names absent on payslips issued before. */
  leave: { leaveTypeCode: string; leaveYear: number; remaining: number; nameVi?: string | null; nameEn?: string | null }[];
  loans: { loanNo: string; loanType: string; recovered: number; outstanding: number }[];
  loanOutstanding?: number | null;
}

/** `PayslipService.PayslipView`. */
export interface Payslip {
  id: UUID;
  runId: UUID;
  runNo: string;
  runType: string;
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  legalEntityId: UUID;
  periodMonth: ISODate;
  payDate?: ISODate | null;
  templateCode?: string | null;
  status: PayslipStatus;
  publishAt?: ISOInstant | null;
  publishedAt?: ISOInstant | null;
  firstViewedAt?: ISOInstant | null;
  needsPrint: boolean;
  printedAt?: ISOInstant | null;
  documentId?: UUID | null;
  supersedesId?: UUID | null;
  withdrawnAt?: ISOInstant | null;
  /** Totals of the content, also in lists where `content` is left out (FE-BUG-018). */
  grossAmount?: number | null;
  netAmount?: number | null;
  /** PAY-P2-12 (Dev2 pay-p2): the payslip's run was reversed (REVERSED); the payslip is labelled, not removed. */
  runReversed?: boolean;
  content?: PayslipContent | null;
}

export interface IssueSummary {
  runId: UUID;
  issued: number;
  kept: number;
  superseded: number;
  withdrawn: number;
  pdfGenerated: number;
  pdfFailed: number;
}

/** `PayslipJobs.Summary`. */
export interface PublishSummary {
  at: ISOInstant;
  issuedRuns: number;
  published: number;
  needsPrint: number;
  failures: number;
}

export type DeliveryStatus = 'QUEUED' | 'SENT' | 'BOUNCED' | 'FAILED' | 'PRINTED';

/** `PayslipDelivery.DeliveryView`: no address, no password. */
export interface Delivery {
  id: UUID;
  /** EMAIL_PDF, EMAIL_LINK or PRINT. */
  channel: string;
  attemptNo: number;
  status: DeliveryStatus;
  sentAt?: ISOInstant | null;
  errorCode?: string | null;
  notificationId?: UUID | null;
  attachmentDocumentId?: UUID | null;
  attachmentSha256?: string | null;
  passwordSetAtUsed?: ISOInstant | null;
  createdAt: ISOInstant;
}

/** `PayslipPrinting.BatchView`: one unencrypted PDF per pay group. */
export interface PrintBatch {
  id: UUID;
  runId: UUID;
  legalEntityId: UUID;
  payGroupId: UUID;
  batchNo: number;
  payslipCount: number;
  documentId?: UUID | null;
  documentSha256?: string | null;
  createdAt: ISOInstant;
}

const P = '/payroll/payslips';

export const payslipsApi = {
  list: (runId: UUID) => http.get<Payslip[]>(P, { params: { runId } }),
  get: (id: UUID) => http.get<Payslip>(`${P}/${id}`),
  pdf: (id: UUID) => http.get<DownloadLink>(`${P}/${id}/pdf`),
  issue: (runId: UUID) => http.post<IssueSummary>(`${P}/runs/${runId}/issue`),
  publishDue: () => http.post<PublishSummary>(`${P}/publish-due`),
  deliveries: (id: UUID) => http.get<Delivery[]>(`${P}/${id}/deliveries`),
  resend: (id: UUID) => http.post<Delivery>(`${P}/${id}/resend`),
  printList: (runId: UUID) => http.get<Payslip[]>(`${P}/runs/${runId}/print-list`),
  needsPrint: (id: UUID, needsPrint: boolean) => http.put<Payslip>(`${P}/${id}/needs-print`, { needsPrint }),
  print: (runId: UUID) => http.post<PrintBatch[]>(`${P}/runs/${runId}/print-batches`),
  batches: (runId: UUID) => http.get<PrintBatch[]>(`${P}/runs/${runId}/print-batches`),
  batchPdf: (batchId: UUID) => http.get<DownloadLink>(`${P}/print-batches/${batchId}/pdf`),
};
