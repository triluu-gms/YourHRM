import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** Types restate `GlMappingService` / `GlExportService` / `GlJournalBuilder` records (US-PAY-101/102, BR-PAY-113). */

export const COST_CATEGORIES = ['ANY', 'DIRECT', 'PRODUCTION_OVERHEAD', 'SELLING', 'ADMIN'] as const;
export const CHARTS = ['TT99', 'TT200', 'TT133', 'OTHER'] as const;
export const SEGMENTS = ['cost_centre', 'org_unit'] as const;
export const SIDES = ['DEBIT', 'CREDIT', 'BOTH', 'NONE'] as const;
export const LINE_KINDS = ['EARNING', 'ALLOWANCE', 'DEDUCTION', 'EMPLOYEE_CONTRIBUTION', 'EMPLOYER_CONTRIBUTION', 'TAX', 'INFORMATION', 'NET'] as const;

/** `GlMappingService.MappingView`; `legalEntityId` null = every legal entity; `validTo` exclusive. */
export interface GlMapping {
  id: UUID;
  legalEntityId?: UUID | null;
  componentCode: string;
  costCategory: string;
  chartOfAccounts: string;
  debitAccount: string;
  creditAccount: string;
  segmentRules: Record<string, string>;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version: number;
}

export interface MappingBody {
  legalEntityId?: UUID | null;
  componentCode: string;
  costCategory: string;
  chartOfAccounts: string;
  debitAccount: string;
  creditAccount: string;
  segmentRules: Record<string, string>;
  validFrom: ISODate;
  validTo?: ISODate | null;
  version?: number | null;
}

export interface UnmappedComponent {
  componentCode: string;
  componentType: string;
  system: boolean;
}

export interface ResultLine {
  employmentId?: UUID | null;
  componentCode: string;
  kind: string;
  amount: number;
  costCategory?: string | null;
  costCentreId?: UUID | null;
  orgUnitId?: UUID | null;
}

export interface JournalLine {
  lineNo: number;
  accountCode: string;
  debit: number;
  credit: number;
  costCentreId?: UUID | null;
  orgUnitId?: UUID | null;
  componentCode?: string | null;
  description?: string | null;
}

export interface Unmapped {
  componentCode: string;
  costCategory: string;
  lines: number;
  amount: number;
}

/** `GlJournalBuilder.Journal` (preview: nothing is stored). */
export interface Journal {
  legalEntityId: UUID;
  postingDate: ISODate;
  lines: JournalLine[];
  totalDebit: number;
  totalCredit: number;
  unmapped: Unmapped[];
}

export type JournalStatus = 'GENERATED' | 'EXPORTED' | 'CANCELLED';

export interface JournalView {
  id: UUID;
  runId: UUID;
  legalEntityId: UUID;
  journalNo: string;
  postingDate: ISODate;
  periodMonth: ISODate;
  status: JournalStatus;
  totalDebit: number;
  totalCredit: number;
  exportFormat?: string | null;
  exportedAt?: ISOInstant | null;
  exportedBy?: UUID | null;
  createdAt: ISOInstant;
  version: number;
}

export interface JournalDetail {
  journal: JournalView;
  lines: JournalLine[];
}

const M = '/payroll/gl-mappings';

export const glApi = {
  mappings: (params: { legalEntityId?: UUID; componentCode?: string; asOf?: ISODate }) => http.get<GlMapping[]>(M, { params: { ...params } }),
  createMapping: (body: MappingBody) => http.post<GlMapping>(M, body),
  updateMapping: (id: UUID, body: MappingBody) => http.put<GlMapping>(`${M}/${id}`, body),
  unmapped: (legalEntityId: UUID, asOf: ISODate) => http.get<UnmappedComponent[]>(`${M}/unmapped`, { params: { legalEntityId, asOf } }),
  preview: (body: { legalEntityId: UUID; postingDate?: ISODate | null; lines: ResultLine[] }) => http.post<Journal>(`${M}/preview-journal`, body),

  journals: (runId: UUID) => http.get<JournalView[]>(`/payroll/runs/${runId}/gl-journals`),
  generate: (runId: UUID, postingDate?: ISODate | null) => http.post<JournalDetail>(`/payroll/runs/${runId}/gl-journals`, { postingDate: postingDate ?? null }),
  journal: (id: UUID) => http.get<JournalDetail>(`/payroll/gl-journals/${id}`),
  filePath: (id: UUID) => `/payroll/gl-journals/${id}/file`,
};
