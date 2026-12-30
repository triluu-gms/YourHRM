import { http, type ISODate, type UUID } from '@/shared/api';

/** `att.toil_ledger.txn_type`. */
export type ToilTxnType = 'EARN' | 'TAKE' | 'EXPIRE' | 'TERMINATE' | 'ADJUST';

/** `ToilRules.Lot`: credited minutes left of one work date x OT category. */
export interface ToilLot {
  workDate: ISODate;
  category: string;
  remainingMin: number;
  remainingOtMin: number;
  expiresOn?: ISODate | null;
}

/** `ToilService.BalanceView`. */
export interface ToilBalance {
  employmentId: UUID;
  asOf: ISODate;
  availableMin: number;
  availableDays: number;
  minutesPerDay: number;
  allowed: boolean;
  policySetId?: UUID | null;
  lots: ToilLot[];
}

/** `ToilStore.Txn`. */
export interface ToilTxn {
  id: UUID;
  employmentId: UUID;
  lotWorkDate: ISODate;
  category: string;
  txnType: ToilTxnType;
  quantityMin: number;
  otMinutes: number;
  txnDate: ISODate;
  expiresOn?: ISODate | null;
  action?: 'PAY' | 'FORFEIT' | null;
  leaveRequestId?: UUID | null;
  reason?: string | null;
}

/** `ToilService.RunResult`. */
export interface ToilRunResult {
  asOf: ISODate;
  employments: number;
  lots: number;
  paidOtMinutes: number;
  forfeitedMinutes: number;
}

export interface ToilAdjustInput {
  minutes: number;
  reason: string;
}

const BASE = '/attendance';

export const toilApi = {
  balance: (employmentId: UUID) => http.get<ToilBalance>(`${BASE}/employments/${employmentId}/toil`),
  ledger: (employmentId: UUID) => http.get<ToilTxn[]>(`${BASE}/employments/${employmentId}/toil-ledger`),
  adjust: (employmentId: UUID, body: ToilAdjustInput) =>
    http.post<ToilBalance>(`${BASE}/employments/${employmentId}/toil-adjustments`, body),
  settle: (employmentId: UUID, lastWorkingDay: ISODate) =>
    http.post<ToilBalance>(`${BASE}/employments/${employmentId}/toil-settlement`, { lastWorkingDay }),
  expire: (asOf: ISODate) => http.post<ToilRunResult>(`${BASE}/toil/expiry`, { asOf }),
  /** PAY or TOIL for an overtime request before its approval. */
  choose: (requestId: UUID, compChoice: 'PAY' | 'TOIL') =>
    http.put<unknown>(`${BASE}/overtime-requests/${requestId}/comp-choice`, { compChoice }),
};
