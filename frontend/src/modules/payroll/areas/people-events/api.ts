import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** Types restate `PeopleEventStore.Intake` / `PeopleEventIntakeService.IntakeView` (BR-PAY-086 P2, BR-PAY-094). */

export const INTAKE_STATUSES = ['APPLIED', 'PENDING', 'NEEDS_REVIEW', 'FAILED', 'IGNORED', 'CANCELLED', 'RECEIVED'] as const;
export const EVENT_TYPES = [
  'people.RewardApproved',
  'people.ExpenseReimbursementApproved',
  'people.AppraisalFinalised',
  'people.AdvanceDeductionRequested',
  'people.TrainingRefundRequested',
  'people.TrainingRefundCancelled',
  'people.SecondmentChanged',
] as const;

export interface Intake {
  id: UUID;
  eventType: string;
  sourceKey: string;
  sourceRefId?: UUID | null;
  employmentId?: UUID | null;
  legalEntityId?: UUID | null;
  effectiveDate?: ISODate | null;
  targetMonth?: ISODate | null;
  amount?: number | null;
  currencyCode?: string | null;
  componentCode?: string | null;
  referenceNo?: string | null;
  action?: string | null;
  status: string;
  payPeriodId?: UUID | null;
  appliedKind?: string | null;
  appliedRefId?: UUID | null;
  message?: string | null;
  attempts: number;
  employeeNo?: string | null;
  fullName?: string | null;
  createdAt: ISOInstant;
  updatedAt: ISOInstant;
  version: number;
}

export interface IntakeView {
  intake: Intake;
  inputs: Record<string, unknown>[];
  order?: Record<string, unknown> | null;
}

export interface IntakeFilter {
  legalEntityId?: UUID;
  employmentId?: UUID;
  status?: string;
  eventType?: string;
}

const B = '/payroll/people-events';

export const peopleEventsApi = {
  list: (f: IntakeFilter) => http.get<Intake[]>(B, { params: { ...f } }),
  get: (id: UUID) => http.get<IntakeView>(`${B}/${id}`),
  retry: (id: UUID) => http.post<IntakeView>(`${B}/${id}/retry`),
  ignore: (id: UUID, reason: string) => http.post<IntakeView>(`${B}/${id}/ignore`, { reason }),
  retryPending: () => http.post<Record<string, number>>(`${B}/retry-pending`),
};
