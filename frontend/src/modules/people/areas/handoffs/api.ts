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
  /** PPL-P2C-09: HR's note closing the last review. */
  reviewResolution?: string | null;
  reviewResolvedAt?: ISOInstant | null;
  /** PPL-P2C-10: the job change of an internal transfer waiting for approval. */
  transferRequestId?: UUID | null;
  assignmentId?: UUID | null;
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
  /** PPL-P2C-12: overrides of the hand-off's codes (Core GENDER list / ISO country). */
  genderCode?: string;
  nationalityCode?: string;
}

/** `handoff-bank-skipped` (PPL-P2C-13, `reason` = validation code) or a bank-account warning; never the number. */
export interface AcceptWarning {
  code: string;
  reason?: string | null;
  message?: string | null;
}

export interface Accepted {
  handoff: Handoff;
  hire: { employmentId: UUID; employeeNo: string; status: string; missingData: string[] };
  packagePulled: boolean;
  bankCreated: boolean;
  warnings: AcceptWarning[];
}

/** PPL-P2C-10: the assignment group of an internal transfer. */
export interface TransferAssignment {
  orgUnitId?: UUID | null;
  positionId?: UUID | null;
  jobTitleId?: UUID | null;
  gradeId?: UUID | null;
  managerEmploymentId?: UUID | null;
  locationId?: UUID | null;
  fte?: number | null;
}

export interface TransferPrefill {
  employmentId: UUID;
  reasonCode: string;
  effectiveDate?: ISODate | null;
  assignment: TransferAssignment;
  compensation?: { salaryBasis?: string | null; baseSalaryAmount?: number | null; agreedNetAmount?: number | null } | null;
}

export interface TransferBody {
  effectiveDate?: ISODate;
  assignment?: TransferAssignment;
  salary?: { payBasis: 'GROSS' | 'NET'; baseSalaryAmount: number; agreedNetAmount?: number };
  signatoryName?: string;
  signatoryTitle?: string;
  comment?: string;
}

export interface Transferred {
  handoff: Handoff;
  assignment: { requestId: UUID; status: string };
  salary?: { requestId: UUID; status: string } | null;
}

const BASE = '/people/hire-handoffs';

export const handoffApi = {
  list: (status?: HandoffStatus) => http.get<Handoff[]>(BASE, { params: { status } }),
  get: (hireId: UUID) => http.get<Handoff>(`${BASE}/${hireId}`),
  accept: (hireId: UUID, body: AcceptBody) => http.post<Accepted>(`${BASE}/${hireId}/accept`, body),
  reject: (hireId: UUID, reasonCode: string, reason: string) =>
    http.post<Handoff>(`${BASE}/${hireId}/reject`, { reasonCode, reason }),
  reviewDone: (hireId: UUID, resolution: string) =>
    http.post<Handoff>(`${BASE}/${hireId}/review-done`, { resolution }),
  transferPrefill: (hireId: UUID) => http.get<TransferPrefill>(`${BASE}/${hireId}/transfer-prefill`),
  transfer: (hireId: UUID, body: TransferBody) => http.post<Transferred>(`${BASE}/${hireId}/transfer`, body),
};
