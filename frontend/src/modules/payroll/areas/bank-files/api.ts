import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** Types restate `BankFileTemplateService` / `BankPaymentFileService` records (US-PAY-099/100, BR-PAY-110). */

export const FILE_FORMATS = ['CSV', 'XLSX', 'FIXED_WIDTH', 'XML'] as const;
export const TRANSFER_SCOPES = ['BOTH', 'SAME_BANK', 'INTERBANK'] as const;
export const ENCODINGS = ['UTF-8', 'UTF-8-BOM', 'UTF-16LE', 'WINDOWS-1258', 'US-ASCII'] as const;

/** `BankFileTemplateService.TemplateView`; `global` = a platform template (read-only for the tenant). */
export interface BankFileTemplate {
  id: UUID;
  code: string;
  bankCode: string;
  name: string;
  templateVersion: number;
  fileFormat: string;
  transferScope: string;
  encoding?: string | null;
  layout: Record<string, unknown>;
  status: 'ACTIVE' | 'INACTIVE';
  global: boolean;
  version: number;
}

/** `BankFileTemplateController.TemplateRequest`; on a new version omitted values come from the base template. */
export interface TemplateBody {
  code?: string | null;
  bankCode?: string | null;
  name?: string | null;
  fileFormat?: string | null;
  transferScope?: string | null;
  encoding?: string | null;
  layout?: Record<string, unknown> | null;
}

export type BankFileStatus = 'GENERATED' | 'FINANCE_APPROVED' | 'SENT' | 'CONFIRMED' | 'PARTIALLY_REJECTED' | 'CANCELLED';

/** `BankPaymentFileService.FileView`: the payer account is masked. */
export interface BankFile {
  id: UUID;
  runId: UUID;
  legalEntityId: UUID;
  payerBankAccountId: UUID;
  payerAccountMasked?: string | null;
  templateId: UUID;
  templateCode: string;
  templateVersion: number;
  fileSeq: number;
  transferScope: string;
  paymentDate: ISODate;
  lineCount: number;
  totalAmount: number;
  status: BankFileStatus;
  generationCount: number;
  createdAt: ISOInstant;
  sentAt?: ISOInstant | null;
  cancelledAt?: ISOInstant | null;
  version: number;
}

export interface BankFileLine {
  lineNo: number;
  employeeNo: string;
  payeeName: string;
  bankCode?: string | null;
  branchCode?: string | null;
  accountNoMasked: string;
  amount: number;
  currencyCode: string;
  /** SAME_BANK, NAPAS or CITAD. */
  transferType: string;
}

export interface BankFileDetail {
  file: BankFile;
  lines: BankFileLine[];
}

/** A payee left out of the files: NO_ACCOUNT or CURRENCY. */
export interface MissingPayee {
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  net: number;
  reason: string;
}

/** `BankPaymentFileService.Generation`; `skipped` = payees with a zero or negative net. */
export interface Generation {
  runId: UUID;
  generation: number;
  files: BankFile[];
  missing: MissingPayee[];
  skipped: number;
}

export interface GenerateBody {
  templateId: UUID;
  interbankTemplateId?: UUID | null;
  payerBankAccountId?: UUID | null;
  paymentDate?: ISODate | null;
}

const T = '/payroll/bank-file-templates';

/** File extension of a template's sample, for the download name. */
export const extensionOf = (fileFormat: string) =>
  ({ CSV: 'csv', XLSX: 'xlsx', FIXED_WIDTH: 'txt', XML: 'xml' })[fileFormat] ?? 'dat';

export const bankFilesApi = {
  templates: (params: { bankCode?: string; status?: string } = {}) => http.get<BankFileTemplate[]>(T, { params: { ...params } }),
  template: (id: UUID) => http.get<BankFileTemplate>(`${T}/${id}`),
  createTemplate: (body: TemplateBody) => http.post<BankFileTemplate>(T, body),
  newVersion: (id: UUID, body: TemplateBody) => http.post<BankFileTemplate>(`${T}/${id}/versions`, body),
  setStatus: (id: UUID, status: 'ACTIVE' | 'INACTIVE', version: number) => http.put<BankFileTemplate>(`${T}/${id}/status`, { status, version }),
  /** The template rendered on fake sample data (a POST answering the file). */
  preview: (id: UUID) => http.post<Blob>(`${T}/${id}/preview`),

  files: (runId: UUID) => http.get<BankFile[]>(`/payroll/runs/${runId}/bank-files`),
  generate: (runId: UUID, body: GenerateBody) => http.post<Generation>(`/payroll/runs/${runId}/bank-files`, body),
  file: (id: UUID) => http.get<BankFileDetail>(`/payroll/bank-files/${id}`),
  contentPath: (id: UUID) => `/payroll/bank-files/${id}/content`,
  markSent: (id: UUID, version: number) => http.post<BankFile>(`/payroll/bank-files/${id}/sent`, { version }),
};
