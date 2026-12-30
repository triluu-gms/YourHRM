import { http, type ISODate, type UUID } from '@/shared/api';

/** Types restate `PaymentMethodService` / `PaymentStore.Method` (BR-PAY-111, Dev4 pay-p2). */

export const PAYMENT_METHODS = ['TRANSFER', 'CASH', 'MIXED'] as const;
export const CASH_TYPES = ['PERCENT', 'FIXED'] as const;

/** How an employment is paid from `validFrom` to `validTo` (exclusive); none = transfer only. */
export interface PaymentMethod {
  id: UUID;
  employmentId: UUID;
  legalEntityId: UUID;
  method: string;
  cashType?: string | null;
  cashValue?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  reason?: string | null;
  status: 'ACTIVE' | 'CANCELLED';
  employeeNo?: string | null;
  fullName?: string | null;
  version: number;
}

export interface PaymentMethodBody {
  employmentId: UUID;
  method: string;
  cashType?: string | null;
  cashValue?: number | null;
  validFrom: ISODate;
  validTo?: ISODate | null;
  reason?: string | null;
}

const M = '/payroll/payment-methods';

export const paymentMethodsApi = {
  list: (f: { legalEntityId?: UUID; employmentId?: UUID }) => http.get<PaymentMethod[]>(M, { params: { ...f } }),
  create: (body: PaymentMethodBody) => http.post<PaymentMethod>(M, body),
  /** Ends the method on `validTo` (exclusive); without a date it is cancelled. */
  end: (id: UUID, validTo: ISODate | null, version: number) => http.post<PaymentMethod>(`${M}/${id}/end`, { validTo, version }),
};
