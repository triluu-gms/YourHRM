import { http, type ISODate, type ISOInstant, type UUID } from '@/shared/api';

/** `hr.hire_handoff.status`. */
export type HandoffStatus = 'RECEIVED' | 'PROCESSED' | 'REJECTED' | 'WITHDRAWN';
export const HANDOFF_STATUSES: HandoffStatus[] = ['RECEIVED', 'PROCESSED', 'REJECTED', 'WITHDRAWN'];

/** `HireHandoffService.Handoff` (no P3). */
export interface Handoff {
  hireId: UUID;
  handoffType: 'NEW_HIRE' | 'INTERNAL_TRANSFER';
  legalEntityId: UUID;
  applicationId?: UUID | null;
  offerId?: UUID | null;
  offerVersion?: number | null;
  matchedPersonId?: UUID | null;
  matchedEmploymentId?: UUID | null;
  familyName?: string | null;
  middleName?: string | null;
  givenName?: string | null;
  fullName?: string | null;
  birthDate?: ISODate | null;
  genderCode?: string | null;
  nationalityCode?: string | null;
  startDate?: ISODate | null;
  assignment: Record<string, unknown>;
  workPermitRequired: boolean;
  availableGroups: string[];
  sourceChannel?: string | null;
  amendSeq: number;
  needsReview: boolean;
  reviewNote?: string | null;
  status: HandoffStatus;
  personId?: UUID | null;
  employmentId?: UUID | null;
  rejectCode?: string | null;
  rejectReason?: string | null;
  receivedAt: ISOInstant;
  processedAt?: ISOInstant | null;
  version: number;
}

/** `HireHandoffController.AcceptBody`: every part optional, defaults from the offer and the pulled package. */
export interface AcceptBody {
  workerCategoryCode?: string;
  hireDate?: ISODate;
  contract?: { contractTypeCode: string; endDate?: ISODate; probationDays?: number };
  salary?: { payBasis: 'GROSS' | 'NET'; baseSalaryAmount: number; agreedNetAmount?: number; siSalaryAmount?: number };
  nationalIdType?: string;
  nationalId?: string;
  taxCode?: string;
  siNumber?: string;
  acknowledgeWarnings?: boolean;
  signatoryName?: string;
  signatoryTitle?: string;
}

export interface Accepted {
  handoff: Handoff;
  hire: { employmentId: UUID; employeeNo: string; status: string; missingData: string[] };
  packagePulled: boolean;
}

const BASE = '/people/hire-handoffs';

export const handoffApi = {
  list: (status?: HandoffStatus) => http.get<Handoff[]>(BASE, { params: { status } }),
  get: (hireId: UUID) => http.get<Handoff>(`${BASE}/${hireId}`),
  accept: (hireId: UUID, body: AcceptBody) => http.post<Accepted>(`${BASE}/${hireId}/accept`, body),
  reject: (hireId: UUID, reasonCode: string, reason: string) =>
    http.post<Handoff>(`${BASE}/${hireId}/reject`, { reasonCode, reason }),
  reviewDone: (hireId: UUID) => http.post<Handoff>(`${BASE}/${hireId}/review-done`),
};
