import { http, saveBlob, type ISODate, type UUID } from '@/shared/api';

/** `SiLedgerService.TYPES` / `STATUSES`. */
export const SI_TYPES = ['SI', 'HI', 'UI', 'OA_OD', 'TU'] as const;
export const SI_STATUSES = ['CONTRIBUTE', 'EXEMPT', 'NO_CONTRIBUTION', 'NOT_PARTICIPATING'] as const;
/** `SiDeclarationService.D02_LT` / `TK1_TS`. */
export const SI_FORMS = ['D02_LT', 'TK1_TS'] as const;

/** `SiContributionHistory.Month`: the current row of one month and insurance type. */
export interface SiMonth {
  id: UUID;
  version: number;
  employmentId: UUID;
  legalEntityId: UUID;
  siUnitCode?: string | null;
  contributionMonth: ISODate;
  insuranceType: string;
  /** RUN, OPENING or ADJUSTMENT. */
  source: string;
  status: string;
  exemptionReasonCode?: string | null;
  basisAmount: number;
  eeRate?: number | null;
  erRate?: number | null;
  eeAmount: number;
  erAmount: number;
}

/** `SiContributionHistory.Years`. */
export interface SiYears {
  personId: UUID;
  asOf: ISODate;
  siMonths: number;
  uiMonths: number;
  siYears: number;
}

/** Body of POST /si-contributions/{id}/adjustments; null amounts default to basis × the row's rates. */
export interface AdjustBody {
  status: string | null;
  exemptionReasonCode: string | null;
  basisAmount: number | null;
  eeAmount: number | null;
  erAmount: number | null;
  version: number;
}

/** `SiDeclarationService.LineView`. */
export interface DeclarationLine {
  lineNo: number;
  employmentId: UUID;
  employeeNo: string;
  fullName: string;
  changeType: string;
  planCode?: string | null;
  fromMonth?: ISODate | null;
  toMonth?: ISODate | null;
  oldBasis?: number | null;
  newBasis?: number | null;
  insuranceTypes: string[];
  reasonCode?: string | null;
}

/** `SiDeclarationService.DeclarationView`; `lines` is empty in the list. */
export interface SiDeclaration {
  id: UUID;
  legalEntityId: UUID;
  siUnitCode?: string | null;
  month: ISODate;
  formCode: string;
  formVersion?: string | null;
  seqNo: number;
  status: string;
  lineCount: number;
  exportedAt?: string | null;
  lines: DeclarationLine[];
  notes: string[];
}

/** `C12ReconciliationService.Difference`. */
export interface C12Difference {
  fund: string;
  employeeNo?: string | null;
  payroll?: number | null;
  notice?: number | null;
  difference?: number | null;
  /** MATCH, AMOUNT_DIFFERS, MISSING_IN_NOTICE or MISSING_IN_PAYROLL. */
  result: string;
}

/** `C12ReconciliationService.Reconciliation`. */
export interface C12Reconciliation {
  legalEntityId: UUID;
  month: ISODate;
  /** LEDGER (posted months) or CALCULATED (not posted yet). */
  source: string;
  funds: C12Difference[];
  employees: C12Difference[];
  reconciledAt?: string | null;
  notes: string[];
}

/** Core import type of the C12-TS notice. */
export const C12_IMPORT_TYPE = 'PAY_C12_TS';

export const siApi = {
  history: (employmentId: UUID) => http.get<SiMonth[]>('/payroll/si-contributions', { params: { employmentId } }),
  years: (employmentId: UUID, asOf: ISODate) => http.get<SiYears>('/payroll/si-contributions/years', { params: { employmentId, asOf } }),
  adjust: (id: UUID, body: AdjustBody) => http.post<SiMonth>(`/payroll/si-contributions/${id}/adjustments`, body),

  declarations: (legalEntityId: UUID, month?: ISODate) =>
    http.get<SiDeclaration[]>('/payroll/si-declarations', { params: { legalEntityId, month } }),
  declaration: (id: UUID) => http.get<SiDeclaration>(`/payroll/si-declarations/${id}`),
  generate: (body: { legalEntityId: UUID; month: ISODate; formCode: string }) => http.post<SiDeclaration>('/payroll/si-declarations/generate', body),
  /** The Excel file to upload through the I-VAN; built on demand, marks the declaration exported. */
  download: async (d: SiDeclaration) => {
    const { blob, fileName } = await http.download(`/payroll/si-declarations/${d.id}/file`);
    saveBlob(blob, fileName ?? `${d.formCode}_${d.month.slice(0, 7)}_${d.seqNo}.xlsx`);
  },
  c12: (legalEntityId: UUID, month: ISODate) => http.get<C12Reconciliation>('/payroll/si-declarations/c12', { params: { legalEntityId, month } }),
};
