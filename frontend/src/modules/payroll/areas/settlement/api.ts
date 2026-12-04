import { http, type ISODate, type UUID } from '@/shared/api';

/** `FinalSettlementService` statuses: OPEN → CALCULATED → SUBMITTED → APPROVED → PAID → CLOSED (or CANCELLED). */
export const SETTLEMENT_STATUSES = ['OPEN', 'CALCULATED', 'SUBMITTED', 'APPROVED', 'PAID', 'CLOSED', 'CANCELLED'] as const;
/** `SettlementItems.MANUAL`: the item codes a user may add, with their kind. */
export const MANUAL_ITEMS: Record<string, 'EARNING' | 'DEDUCTION'> = {
  SETTLEMENT_OTHER_EARNING: 'EARNING',
  TRAINING_REFUND: 'DEDUCTION',
  SETTLEMENT_DAMAGE: 'DEDUCTION',
  SETTLEMENT_OTHER_DEDUCTION: 'DEDUCTION',
};
/** `SeveranceService.kind`. */
export const SEVERANCE_KINDS = ['SEVERANCE', 'JOB_LOSS', 'NONE'] as const;
/** Service period kinds counted by `Severance`. */
export const PERIOD_KINDS = ['WORKED', 'RECOGNISED_PRIOR', 'PAID_SEVERANCE', 'PAID_JOB_LOSS', 'EXCLUDED'] as const;
export const INITIATED_BY = ['EMPLOYEE', 'EMPLOYER'] as const;

/** `FinalSettlementService.ItemView`; source MANUAL, LEAVE, NOTICE or SEVERANCE. */
export interface SettlementItem {
  code: string;
  kind: string;
  amount: number;
  taxable?: number | null;
  source: string;
  note?: string | null;
}

/** `FinalSettlementService.SettlementView`. */
export interface Settlement {
  id: UUID;
  employmentId: UUID;
  personId: UUID;
  legalEntityId: UUID;
  employeeNo?: string | null;
  terminationDate: ISODate;
  lastWorkingDate?: ISODate | null;
  reasonCode?: string | null;
  separationType?: string | null;
  initiatedBy?: string | null;
  noticeShortfallDays?: number | null;
  deadlineDate?: ISODate | null;
  overdue: boolean;
  status: string;
  runId?: UUID | null;
  items: SettlementItem[];
  serviceMonths?: number | null;
  paidServiceMonths?: number | null;
  uiMonthsExcluded?: number | null;
  severanceBasisAmount?: number | null;
  severanceAmount?: number | null;
  severanceKind?: string | null;
  statementDocumentId?: UUID | null;
  statementLanguage?: string | null;
  paidAt?: ISODate | null;
  version: number;
  severanceYears?: number | null;
}

export interface OpenBody {
  employmentId: UUID;
  terminationDate: ISODate;
  lastWorkingDate: ISODate | null;
  reasonCode: string | null;
  initiatedBy: string | null;
  noticeShortfallDays: number | null;
}

export interface ServicePeriod {
  kind: string;
  from: ISODate;
  to: ISODate;
}

export const settlementApi = {
  list: (p: { legalEntityId?: UUID; status?: string }) => http.get<Settlement[]>('/payroll/final-settlements', { params: { ...p } }),
  get: (id: UUID) => http.get<Settlement>(`/payroll/final-settlements/${id}`),
  open: (body: OpenBody) => http.post<Settlement>('/payroll/final-settlements', body),
  items: (id: UUID, items: { code: string; amount: number; note: string | null }[]) =>
    http.put<Settlement>(`/payroll/final-settlements/${id}/items`, { items }),
  severance: (id: UUID, body: { kind: string | null; servicePeriods: ServicePeriod[] | null }) =>
    http.post<Settlement>(`/payroll/final-settlements/${id}/severance`, body),
  cancel: (id: UUID, reason: string) => http.post<Settlement>(`/payroll/final-settlements/${id}/cancel`, { reason }),
  statement: (id: UUID, language: string) => http.post<Settlement>(`/payroll/final-settlements/${id}/statement`, { language }),
};
