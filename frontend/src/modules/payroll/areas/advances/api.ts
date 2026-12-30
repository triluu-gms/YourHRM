import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** Types restate `AdvanceService` records (BR-PAY-090, Dev4 pay-p2). */

export const ADVANCE_STATUSES = ['PENDING_APPROVAL', 'APPROVED', 'REJECTED', 'CANCELLED', 'PAID', 'RECOVERED'] as const;
export const PAY_CHANNELS = ['OUTSIDE_PAYROLL', 'ADVANCE_RUN'] as const;

/** `AdvanceService.AdvanceView`: `status` RECOVERED once the SALARY_ADVANCE loan is settled. */
export interface Advance {
  id: UUID;
  requestNo: string;
  employmentId: UUID;
  employeeNo?: string | null;
  fullName?: string | null;
  legalEntityId: UUID;
  deductionMonth: ISODate;
  amount: number;
  capAmount?: number | null;
  payChannel: string;
  status: string;
  reason?: string | null;
  requestedBySelf: boolean;
  loanId?: UUID | null;
  loanStatus?: string | null;
  outstanding?: number | null;
  variableInputId?: UUID | null;
  payPeriodId?: UUID | null;
  paidAt?: ISODate | null;
  decidedAt?: ISOInstant | null;
  createdAt: ISOInstant;
  version: number;
}

/** `AdvanceService.Cap`: what may still be asked for in the deduction month. */
export interface AdvanceCap {
  employmentId: UUID;
  deductionMonth: ISODate;
  salary?: number | null;
  maxPercent: number;
  basis: string;
  cap: number;
  alreadyRequested: number;
  available: number;
}

export interface AdvanceBody {
  employmentId: UUID;
  deductionMonth: ISODate;
  amount: number;
  payChannel?: string | null;
  reason?: string | null;
}

export interface AdvanceFilter {
  legalEntityId?: UUID;
  employmentId?: UUID;
  status?: string;
}

const A = '/payroll/advances';
const ESS = '/payroll/ess/advances';

export const advancesApi = {
  list: (f: AdvanceFilter) => http.get<Advance[]>(A, { params: { ...f } }),
  get: (id: UUID) => http.get<Advance>(`${A}/${id}`),
  cap: (employmentId: UUID, deductionMonth: ISODate) => http.get<AdvanceCap>(`${A}/cap`, { params: { employmentId, deductionMonth } }),
  request: (body: AdvanceBody) => http.post<Advance>(A, body),
  paid: (id: UUID, paidAt: ISODate | null, version: number) => http.post<Advance>(`${A}/${id}/paid`, { paidAt, version }),
  cancel: (id: UUID, reason: string | null, version: number) => http.post<Advance>(`${A}/${id}/cancel`, { reason, version }),
  mine: (employmentId: UUID) => http.get<Advance[]>(ESS, { params: { employmentId } }),
  myCap: (employmentId: UUID, deductionMonth: ISODate) => http.get<AdvanceCap>(`${ESS}/cap`, { params: { employmentId, deductionMonth } }),
  requestMine: (body: AdvanceBody) => http.post<Advance>(ESS, body),
  cancelMine: (id: UUID, version: number) => http.post<Advance>(`${ESS}/${id}/cancel`, { version }),
};
